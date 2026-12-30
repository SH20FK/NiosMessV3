package ru.nios.mess.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import ru.nios.mess.core.crypto.AndroidKeyStoreVault
import ru.nios.mess.core.crypto.NiosCryptoEngine
import ru.nios.mess.core.crypto.OrdinaryBackup
import ru.nios.mess.core.crypto.StoredIdentityKeys
import ru.nios.mess.core.crypto.StoredSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class WsActionException(val action: String, override val message: String) : Exception(message)

internal data class WsEventSource(val generation: Long, val owner: Long?)

internal class WsEventQueue(current: () -> WsEventSource) {
    private val queue = MutableSharedFlow<Pair<WsEventSource, WsPushEvent>>(extraBufferCapacity = 128)
    // Each collector can lag independently, including across logout and a fresh login.
    val events: Flow<WsPushEvent> = queue.mapNotNull { (source, event) ->
        event.takeIf { source == current() && (source.owner != null || it is WsPushEvent.RegionUnavailable) }
    }

    fun offer(source: WsEventSource, event: WsPushEvent) = queue.tryEmit(source to event)
}

internal class WsReplies {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Result<JsonElement>>>()

    suspend fun request(id: String, action: String, timeoutMs: Long, send: () -> Boolean): Result<JsonElement> {
        val reply = CompletableDeferred<Result<JsonElement>>()
        pending[id] = reply
        try {
            if (!send()) return Result.failure(WsActionException(action, "Не удалось отправить кадр"))
            // Only our deadline becomes an RPC failure. Caller cancellation still propagates.
            return withTimeoutOrNull(timeoutMs) { reply.await() }
                ?: Result.failure(WsActionException(action, "Сервер не ответил вовремя"))
        } finally {
            pending.remove(id, reply)
        }
    }

    fun complete(id: String, result: Result<JsonElement>): Boolean = pending.remove(id)?.complete(result) == true

    fun failAll(error: Exception) {
        for (id in pending.keys) complete(id, Result.failure(error))
    }
}

/**
 * Persistent encrypted WebSocket transport for `wss://ni-os.ru/ws`.
 *
 */
class NiosWsClient(
    private val httpClient: OkHttpClient,
    private val vault: AndroidKeyStoreVault,
    private val wsUrl: String = "wss://ni-os.ru/ws",
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _connectionState = MutableStateFlow<WsConnectionState>(WsConnectionState.Disconnected)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    private var generation = 0L
    @Synchronized private fun eventSource() = WsEventSource(generation, accountId)
    private val queue = WsEventQueue(::eventSource)
    val events: Flow<WsPushEvent> = queue.events

    private val replies = WsReplies()
    // Serialize all persistent session writes with final logout. Socket callbacks
    // only take the short-lived monitor and never wait for disk or RPCs.
    private val sessionWrites = Mutex()
    private val shouldReconnect = AtomicBoolean(false)

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var transportKeyB64: String? = null

    @Volatile
    private var clientWsPrivateB64: String? = null

    private val sessionRef = AtomicReference<StoredSession?>(null)
    private var activeSession: StoredSession?
        get() = sessionRef.get()
        set(value) = sessionRef.set(value)

    val accountId: Long? get() = activeSession?.userId

    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var handshakeDeferred: CompletableDeferred<Unit>? = null

    suspend fun startSession(session: StoredSession) = sessionWrites.withLock {
        if (_connectionState.value is WsConnectionState.RegionUnavailable) return@withLock
        if (webSocket != null || shouldReconnect.get()) return@withLock
        // The activity can have read its snapshot just before logout acquired the mutex.
        if (session.messengerToken.isNullOrBlank() || vault.loadSession() != session) {
            _connectionState.value = WsConnectionState.AuthRequired("Войдите снова.")
            return@withLock
        }
        synchronized(this) {
            activeSession = session
            shouldReconnect.set(true)
            connectInternal()
            Unit
        }
    }

    /** The device grant is transient. Persist only the messenger session returned by /ws. */
    suspend fun signIn(oauthToken: String, onAccountChange: suspend () -> Unit) {
        val socket = sessionWrites.withLock {
            disconnect()
            connectInternal()
        }
        try {
            val handshake = synchronized(this) {
                check(socket === webSocket)
                checkNotNull(handshakeDeferred)
            }
            withTimeoutOrNull(20_000) { handshake.await() } ?: throw SignInFailure("Сервер не ответил вовремя")
            synchronized(this) {
                check(socket === webSocket)
                _connectionState.value = WsConnectionState.Authenticating
            }
            val reply = sendRawRequest(
                "login_nios_id", loginPayload(oauthToken), includeToken = false,
                socket = socket,
            ).getOrThrow()
            val login = json.decodeFromJsonElement<WsLoginNiosIdResult>(reply)
            require(login.accessToken.isNotBlank() && login.userId > 0)
            sessionWrites.withLock {
                check(socket === webSocket)
                val previous = vault.loadSession()
                val sameOwner = previous?.userId == login.userId &&
                    (previous.niosId == null || login.niosId == null || previous.niosId == login.niosId)
                if (!sameOwner) onAccountChange()
                val session = StoredSession(
                    messengerToken = login.accessToken, userId = login.userId,
                    niosId = login.niosId, username = login.username, displayName = login.displayName,
                    identity = previous?.takeIf { sameOwner }?.identity,
                )
                check(socket === webSocket)
                vault.saveSession(session)
                synchronized(this) {
                    check(socket === webSocket)
                    activeSession = session
                    shouldReconnect.set(true)
                }
            }
            finishBootstrap(socket)
        } catch (e: Exception) {
            synchronized(this) {
                if (socket === webSocket && _connectionState.value !is WsConnectionState.RegionUnavailable) disconnect()
            }
            throw e
        }
    }

    suspend fun logout() = withContext(NonCancellable) {
        sessionWrites.withLock {
            try {
                vault.clearSession()
                webSocket?.let { socket ->
                    sendRawRequest("logout", JsonObject(emptyMap()), true, socket, timeoutMs = 2_500)
                }
            } finally {
                disconnect()
                vault.clearSession()
            }
            Unit
        }
    }

    @Synchronized
    fun disconnect(stopReconnect: Boolean = true) {
        generation++
        if (stopReconnect) {
            activeSession = null
            shouldReconnect.set(false)
            reconnectJob?.cancel()
            reconnectJob = null
        }
        heartbeatJob?.cancel()
        heartbeatJob = null
        val previous = webSocket
        webSocket = null
        previous?.close(1000, "Client disconnect")
        handshakeDeferred?.completeExceptionally(SignInFailure("Соединение закрыто"))
        transportKeyB64 = null
        clientWsPrivateB64 = null
        replies.failAll(WsActionException("connection", "Соединение закрыто"))
        if (stopReconnect) {
            _connectionState.value = WsConnectionState.Disconnected
        }
    }

    suspend fun getCurrentSession(): StoredSession? {
        return activeSession
    }

    @Synchronized
    private fun connectInternal(): WebSocket {
        webSocket?.let { return it }
        generation++

        _connectionState.value = if (reconnectAttempt == 0) {
            WsConnectionState.Connecting
        } else {
            WsConnectionState.Reconnecting(reconnectAttempt)
        }

        transportKeyB64 = null
        clientWsPrivateB64 = null
        handshakeDeferred = CompletableDeferred()

        val request = Request.Builder().url(wsUrl).build()
        val socket = httpClient.newWebSocket(request, Listener())
        webSocket = socket
        if (shouldReconnect.get()) scope.launch {
            delay(20_000)
            synchronized(this@NiosWsClient) {
                if (socket === webSocket && transportKeyB64 == null) handleDisconnect(socket)
            }
        }
        return socket
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(this@NiosWsClient) {
                if (webSocket !== this@NiosWsClient.webSocket) return
                _connectionState.value = WsConnectionState.Handshaking
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            // OkHttp already invokes this on its reader thread, in wire order.
            // Never reorder an edit/delete behind an independently launched decode.
            val (source, key) = synchronized(this@NiosWsClient) {
                if (webSocket !== this@NiosWsClient.webSocket) return
                eventSource() to transportKeyB64
            }
            try {
                handleIncoming(webSocket, source, key, text)
            } catch (_: IllegalArgumentException) {
                // Ignore malformed push fields without killing the reader.
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            handleDisconnect(webSocket, regionBlocked = code == 4403)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            handleDisconnect(webSocket)
        }
    }

    @Synchronized
    private fun handleDisconnect(socket: WebSocket, regionBlocked: Boolean = false) {
        if (socket !== webSocket) return
        generation++
        if (regionBlocked || _connectionState.value is WsConnectionState.RegionUnavailable) {
            shouldReconnect.set(false)
            if (_connectionState.value !is WsConnectionState.RegionUnavailable) {
                _connectionState.value = WsConnectionState.RegionUnavailable("https://ni-os.ru/id/appeal")
            }
            handshakeDeferred?.completeExceptionally(SignInFailure("Регион недоступен"))
        }
        handshakeDeferred?.completeExceptionally(SignInFailure("Не удалось подключиться к NiosMess."))
        heartbeatJob?.cancel()
        heartbeatJob = null
        webSocket = null
        socket.cancel()
        transportKeyB64 = null
        clientWsPrivateB64 = null
        replies.failAll(WsActionException("connection", "Соединение потеряно"))
        if (shouldReconnect.get()) {
            scheduleReconnect()
        } else if (_connectionState.value !is WsConnectionState.RegionUnavailable) {
            _connectionState.value = WsConnectionState.Disconnected
        }
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        val expected = generation
        reconnectAttempt += 1
        _connectionState.value = WsConnectionState.Reconnecting(reconnectAttempt)
        val delayMs = (1000L * (1L shl (reconnectAttempt - 1).coerceAtMost(4))).coerceAtMost(15_000L)
        reconnectJob = scope.launch {
            delay(delayMs)
            synchronized(this@NiosWsClient) {
                if (expected != generation || !shouldReconnect.get()) return@launch
                reconnectJob = null
                connectInternal()
            }
        }
    }

    private fun handleIncoming(socket: WebSocket, source: WsEventSource, currentKey: String?, rawFrame: String) {
        val plainText = if (currentKey != null) {
            runCatching { NiosCryptoEngine.decryptFrame(currentKey, rawFrame) }.getOrElse { return }
        } else {
            rawFrame
        }

        val root = runCatching { json.parseToJsonElement(plainText).jsonObject }.getOrNull() ?: return
        dispatchFrame(socket, source, root)
    }

    @Synchronized
    private fun dispatchFrame(socket: WebSocket, source: WsEventSource, root: JsonObject) {
        if (socket !== webSocket || source != eventSource()) return
        val action = root["action"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val requestId = root["request_id"]?.jsonPrimitive?.contentOrNull
        val error = root["error"]?.jsonPrimitive?.contentOrNull
        val payload = root["payload"] ?: JsonObject(emptyMap())

        // 1. Server initial key_exchange -> initiate X25519 secure_key_exchange
        if (action == "key_exchange" && transportKeyB64 == null) {
            val kp = NiosCryptoEngine.newWsKeypair()
            clientWsPrivateB64 = kp.privateKeyB64
            val reqId = UUID.randomUUID().toString()
            val req = WsRequestEnvelope(
                action = "secure_key_exchange",
                payload = buildJsonObject { put("client_public_key", kp.publicKeyB64) },
                requestId = reqId,
            )
            // Handshake request is sent unencrypted per backend spec.
            socket.send(json.encodeToString(req))
            return
        }

        // 2. Server secure_key_exchange response (sent unencrypted)
        if (action == "secure_key_exchange" && transportKeyB64 == null) {
            val serverPub = (payload as? JsonObject)?.get("server_public_key")?.jsonPrimitive?.contentOrNull
            val priv = clientWsPrivateB64
            if (serverPub != null && priv != null) {
                runCatching { NiosCryptoEngine.deriveTransportKey(priv, serverPub) }
                    .onSuccess { key ->
                        transportKeyB64 = key
                        clientWsPrivateB64 = null
                        handshakeDeferred?.complete(Unit)
                        if (shouldReconnect.get()) scope.launch {
                            runCatching { authenticateAndBootstrap(socket) }.onFailure {
                                if (shouldReconnect.get()) handleDisconnect(socket)
                            }
                        }
                    }
                    .onFailure {
                        handleDisconnect(socket)
                    }
            }
            return
        }

        // A region block can itself be the response to an RPC.
        if (action == "region_unavailable") {
            dispatchPushEvent(socket, source, action, payload, error)
            return
        }
        if (transportKeyB64 == null && action != "error") return
        // 3. Late RPC responses must not turn into push events after cancellation.
        if (requestId != null) {
            val result: Result<JsonElement> = if (error.isNullOrBlank()) Result.success(payload)
                else Result.failure(WsActionException(action, error))
            replies.complete(requestId, result)
            return
        }

        // 4. Push events
        dispatchPushEvent(socket, source, action, payload, error)
    }

    private suspend fun authenticateAndBootstrap(socket: WebSocket) {
        val session = synchronized(this) {
            if (socket !== webSocket || !shouldReconnect.get()) return
            _connectionState.value = WsConnectionState.Authenticating
            activeSession ?: return
        }
        val result = sendRawRequest("me_info", JsonObject(emptyMap()), includeToken = true, socket = socket)
        if (socket !== webSocket) return
        when {
            isSessionExpiredError(result.exceptionOrNull()?.message) -> expireSession(socket)
            result.isFailure -> handleDisconnect(socket)
            else -> {
                val me = result.getOrNull() as? JsonObject
                val accountId = me?.get("id")?.jsonPrimitive?.longOrNull ?: session.userId
                check(accountId == session.userId)
                val updated = session.copy(
                    userId = accountId,
                    username = me?.get("username")?.jsonPrimitive?.contentOrNull ?: session.username,
                    displayName = me?.get("display_name")?.jsonPrimitive?.contentOrNull ?: session.displayName,
                )
                sessionWrites.withLock {
                    if (socket !== webSocket || activeSession !== session) return
                    vault.saveSession(updated)
                    if (socket !== webSocket || !sessionRef.compareAndSet(session, updated)) return
                }
                finishBootstrap(socket)
            }
        }
    }

    private suspend fun finishBootstrap(socket: WebSocket) {
        withContext(Dispatchers.IO) { ensureDeviceKeysAndE2ee(socket) }
        synchronized(this) {
            if (socket !== webSocket || !shouldReconnect.get()) throw SignInFailure("Соединение прервано.")
            reconnectAttempt = 0
            _connectionState.value = WsConnectionState.Connected
            startHeartbeat(socket)
        }
    }

    private suspend fun expireSession(socket: WebSocket) = sessionWrites.withLock {
        val expired = synchronized(this) {
            if (socket !== webSocket || !shouldReconnect.get()) return@withLock
            val session = activeSession ?: return@withLock
            disconnect()
            session
        }
        withContext(NonCancellable) {
            try {
                vault.saveSession(expired.copy(messengerToken = null))
            } finally {
                _connectionState.value = WsConnectionState.AuthRequired("Сессия истекла. Войдите снова.")
            }
        }
    }

    /** A local session may be unlocked later by the owner from a previously enrolled phone. */
    suspend fun installIdentity(expected: StoredSession, identity: StoredIdentityKeys) = sessionWrites.withLock {
        check(expected === activeSession)
        val updated = vault.updateIdentity(expected, identity)
        check(sessionRef.compareAndSet(expected, updated))
    }

    private suspend fun ensureDeviceKeysAndE2ee(socket: WebSocket) {
        if (socket !== webSocket) return
        val session = activeSession ?: return
        val userId = session.userId ?: return
        val status = sendRawRequest(
            action = "ordinary_e2ee",
            payload = buildJsonObject { put("op", "status") },
            includeToken = true,
            socket = socket,
        ).mapCatching { it.ordinaryStatus(userId) }.getOrNull() ?: return
        if (socket !== webSocket || session !== activeSession) return

        // This is an account key. Publishing it as a per-device secret-chat key would
        // incorrectly identify every restored device as the original secret-chat session.
        val existing = session.identity
        if (status.identity != null) {
            if (existing != null && !existing.registeredOnServer &&
                status.identity.publicIdentity().matches(existing) && existing.backupB64 == status.backup
            ) {
                installIdentity(session, existing.copy(registeredOnServer = true))
            }
            return
        }
        if (existing?.registeredOnServer == true) return
        val identity = existing ?: OrdinaryBackup.create(userId).also {
            // Persist first so loss of the registration reply is safe to retry.
            installIdentity(session, it)
        }
        val pending = activeSession ?: return
        if (pending.identity !== identity || pending.userId != userId) return
        val registered = sendRawRequest(
            action = "ordinary_e2ee",
            payload = buildJsonObject {
                put("op", "register")
                put("epoch", identity.epoch)
                put("dh", identity.dhPublicB64)
                put("ed", identity.edPublicB64)
                put("backup", identity.backupB64)
                put("signature", identity.registerSignatureB64)
            },
            includeToken = true,
            socket = socket,
        ).mapCatching { response ->
            json.decodeFromJsonElement<OrdinaryE2eeIdentityDto>(response.jsonObject.getValue("identity"))
                .publicIdentity()
        }.getOrNull() ?: return
        if (socket === webSocket && registered.userId == userId && registered.matches(identity)) {
            installIdentity(pending, identity.copy(registeredOnServer = true))
        }
    }

    private fun startHeartbeat(socket: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && webSocket === socket) {
                delay(35_000L)
                sendRawRequest("ping", JsonObject(emptyMap()), includeToken = true, socket = socket)
            }
        }
    }

    suspend fun request(
        action: String,
        payload: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long = 15_000L,
    ): Result<JsonElement> {
        val current = webSocket ?: return Result.failure(WsActionException(action, "Нет соединения"))
        val first = sendRawRequest(action, payload, includeToken = true, socket = current, timeoutMs = timeoutMs)
        if (current !== webSocket) return Result.failure(WsActionException(action, "Соединение изменилось"))
        if (first.isFailure && action != "kick_session" && isSessionExpiredError(first.exceptionOrNull()?.message)) {
            expireSession(current)
        }
        return first
    }

    private suspend fun sendRawRequest(
        action: String,
        payload: JsonObject,
        includeToken: Boolean,
        socket: WebSocket,
        timeoutMs: Long = 15_000L,
    ): Result<JsonElement> {
        val (key, token) = synchronized(this) {
            if (socket !== webSocket) return Result.failure(WsActionException(action, "Соединение изменилось"))
            val key = transportKeyB64 ?: return Result.failure(WsActionException(action, "Рукопожатие не завершено"))
            key to activeSession?.messengerToken
        }
        val reqId = UUID.randomUUID().toString()

        val envelope = WsRequestEnvelope(
            action = action,
            payload = payload,
            requestId = reqId,
            token = if (includeToken) token else null,
            messageId = UUID.randomUUID().toString(),
        )

        val encrypted = runCatching {
            NiosCryptoEngine.encryptFrame(key, json.encodeToString(envelope))
        }.getOrElse {
            return Result.failure(it)
        }

        return replies.request(reqId, action, timeoutMs) {
            synchronized(this) {
                socket === webSocket && socket.send(encrypted)
            }
        }
    }

    private fun dispatchPushEvent(
        socket: WebSocket, source: WsEventSource, action: String, payload: JsonElement, error: String?,
    ) {
        if (socket !== webSocket || source != eventSource()) return
        fun publish(event: WsPushEvent) {
            if (!queue.offer(source, event)) handleDisconnect(socket)
        }
        val obj = payload as? JsonObject
        when (action) {
            "new_message" -> if (obj != null) {
                runCatching { json.decodeFromJsonElement<WsMessageDto>(obj) }
                    .onSuccess { publish(WsPushEvent.NewMessage(it)) }
            }
            // Backend quirk #4: chat_handler emits message_edited, call_handler emits edit_message
            "message_edited", "edit_message" -> if (obj != null) {
                runCatching { json.decodeFromJsonElement<WsMessageDto>(obj) }
                    .onSuccess { publish(WsPushEvent.MessageEdited(it)) }
            }
            "message_deleted" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                val msgId = obj["message_id"]?.jsonPrimitive?.longOrNull
                    ?: obj["id"]?.jsonPrimitive?.longOrNull ?: return
                publish(WsPushEvent.MessageDeleted(chatId, msgId))
            }
            "message_reaction" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                val msgId = obj["message_id"]?.jsonPrimitive?.longOrNull ?: return
                val update = ReactionUpdate.parse(obj) ?: return
                publish(WsPushEvent.MessageReaction(chatId, msgId, update))
            }
            "chat_read" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                publish(WsPushEvent.ChatRead(chatId, obj["user_id"]?.jsonPrimitive?.longOrNull))
            }
            "chat_updated" -> publish(WsPushEvent.ChatUpdated(obj?.get("chat_id")?.jsonPrimitive?.longOrNull))
            "chat_state_changed" -> publish(WsPushEvent.ChatStateChanged)
            "who_writing" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                val userId = obj["user_id"]?.jsonPrimitive?.longOrNull ?: return
                publish(WsPushEvent.Typing(chatId, userId))
            }
            "user_status" -> {
                val userId = obj?.get("user_id")?.jsonPrimitive?.longOrNull ?: return
                val online = obj["is_online"]?.jsonPrimitive?.booleanOrNull ?: false
                publish(WsPushEvent.UserStatus(userId, online))
            }
            "region_unavailable" -> {
                val appeal = obj?.get("appeal_url")?.jsonPrimitive?.contentOrNull ?: "https://ni-os.ru/id/appeal"
                shouldReconnect.set(false)
                _connectionState.value = WsConnectionState.RegionUnavailable(appeal)
                handleDisconnect(socket, regionBlocked = true)
                queue.offer(eventSource(), WsPushEvent.RegionUnavailable(appeal))
            }
            "error" -> if (isSessionExpiredError(error)) {
                scope.launch { expireSession(socket) }
            }
        }
    }

    companion object {
        internal fun loginPayload(token: String) = buildJsonObject {
            put("oauth_access_token", token)
            put("device_info", "NiosMess V3 Android")
        }

        internal fun isSessionExpiredError(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return "session expired" in lower ||
                "session not found" in lower ||
                "unauthorized" in lower ||
                "niosid authorization required" in lower ||
                "niosid session is invalid or expired" in lower
        }
    }
}
