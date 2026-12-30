package ru.nios.mess.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import ru.nios.mess.core.crypto.AndroidKeyStoreVault
import ru.nios.mess.core.crypto.NiosCryptoEngine
import ru.nios.mess.core.crypto.StoredIdentityKeys
import ru.nios.mess.core.crypto.StoredSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class WsActionException(val action: String, override val message: String) : Exception(message)

/**
 * Persistent encrypted WebSocket transport for `wss://ni-os.ru/ws`.
 *
 * Uses the Rust UniFFI core for X25519 + HKDF-SHA256 + AES-256-GCM frame encryption,
 * silently renews expired 24-hour messenger sessions using the stored 30-day Nios ID
 * central session, and handles both `message_edited` and `edit_message` server events.
 */
class NiosWsClient(
    private val httpClient: OkHttpClient,
    private val authClient: NiosIdAuthClient,
    private val vault: AndroidKeyStoreVault,
    private val wsUrl: String = "wss://ni-os.ru/ws",
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _connectionState = MutableStateFlow<WsConnectionState>(WsConnectionState.Disconnected)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<WsPushEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<WsPushEvent> = _events.asSharedFlow()

    private val pending = ConcurrentHashMap<String, CompletableDeferred<Result<JsonElement>>>()
    private val refreshMutex = Mutex()
    private val connectMutex = Mutex()
    private val shouldReconnect = AtomicBoolean(false)

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var transportKeyB64: String? = null

    @Volatile
    private var clientWsPrivateB64: String? = null

    @Volatile
    private var activeSession: StoredSession? = null

    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var handshakeDeferred: CompletableDeferred<Unit>? = null

    suspend fun startSession(session: StoredSession? = null) {
        shouldReconnect.set(true)
        if (session != null) {
            activeSession = session
            vault.saveSession(session)
        } else if (activeSession == null) {
            activeSession = vault.loadSession()
        }
        if (activeSession == null) {
            _connectionState.value = WsConnectionState.AuthRequired("Требуется вход в Nios ID")
            return
        }
        connectInternal()
    }

    fun disconnect(stopReconnect: Boolean = true) {
        if (stopReconnect) {
            shouldReconnect.set(false)
            reconnectJob?.cancel()
            reconnectJob = null
        }
        heartbeatJob?.cancel()
        heartbeatJob = null
        webSocket?.close(1000, "Client disconnect")
        webSocket = null
        transportKeyB64 = null
        clientWsPrivateB64 = null
        failAllPending(WsActionException("connection", "Соединение закрыто"))
        if (stopReconnect) {
            _connectionState.value = WsConnectionState.Disconnected
        }
    }

    suspend fun getCurrentSession(): StoredSession? {
        return activeSession ?: vault.loadSession()?.also { activeSession = it }
    }

    private suspend fun connectInternal() = connectMutex.withLock {
        if (webSocket != null && _connectionState.value == WsConnectionState.Connected) return@withLock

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
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            _connectionState.value = WsConnectionState.Handshaking
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch { handleIncoming(text) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (code == 4403) {
                shouldReconnect.set(false)
                _connectionState.value = WsConnectionState.RegionUnavailable("https://ni-os.ru/id/appeal")
                return
            }
            handleDisconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            handleDisconnect()
        }
    }

    private fun handleDisconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        webSocket = null
        transportKeyB64 = null
        clientWsPrivateB64 = null
        failAllPending(WsActionException("connection", "Соединение потеряно"))
        if (shouldReconnect.get()) {
            scheduleReconnect()
        } else {
            _connectionState.value = WsConnectionState.Disconnected
        }
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            reconnectAttempt += 1
            _connectionState.value = WsConnectionState.Reconnecting(reconnectAttempt)
            val delayMs = (1000L * (1L shl (reconnectAttempt - 1).coerceAtMost(4))).coerceAtMost(15_000L)
            delay(delayMs)
            if (shouldReconnect.get()) {
                connectInternal()
            }
        }
    }

    private suspend fun handleIncoming(rawFrame: String) {
        val currentKey = transportKeyB64
        val plainText = if (currentKey != null) {
            runCatching { NiosCryptoEngine.decryptFrame(currentKey, rawFrame) }.getOrElse { return }
        } else {
            rawFrame
        }

        val root = runCatching { json.parseToJsonElement(plainText).jsonObject }.getOrNull() ?: return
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
            webSocket?.send(json.encodeToString(req))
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
                        scope.launch { authenticateAndBootstrap() }
                    }
                    .onFailure {
                        handleDisconnect()
                    }
            }
            return
        }

        // 3. Match RPC response by request_id
        if (requestId != null) {
            pending.remove(requestId)?.let { deferred ->
                if (!error.isNullOrBlank()) {
                    deferred.complete(Result.failure(WsActionException(action, error)))
                } else {
                    deferred.complete(Result.success(payload))
                }
                return
            }
        }

        // 4. Push events
        dispatchPushEvent(action, payload, error)
    }

    private suspend fun authenticateAndBootstrap() {
        _connectionState.value = WsConnectionState.Authenticating
        val session = getCurrentSession()
        if (session == null) {
            _connectionState.value = WsConnectionState.AuthRequired("Войдите через Nios ID")
            return
        }

        try {
            if (session.messengerToken.isNullOrBlank()) {
                renewMessengerSession(session)
            } else {
                // Validate existing 24h session with me_info
                val meRes = sendRawRequest("me_info", JsonObject(emptyMap()), includeToken = true)
                if (meRes.isFailure && isSessionExpiredError(meRes.exceptionOrNull()?.message)) {
                    renewMessengerSession(session)
                } else if (meRes.isSuccess) {
                    val meObj = meRes.getOrNull()?.jsonObject
                    val uid = meObj?.get("id")?.jsonPrimitive?.longOrNull ?: session.userId
                    val uname = meObj?.get("username")?.jsonPrimitive?.contentOrNull ?: session.username
                    val dname = meObj?.get("display_name")?.jsonPrimitive?.contentOrNull ?: session.displayName
                    val updated = session.copy(userId = uid, username = uname, displayName = dname)
                    activeSession = updated
                    vault.saveSession(updated)
                }
            }

            ensureDeviceKeysAndE2ee()
            reconnectAttempt = 0
            _connectionState.value = WsConnectionState.Connected
            startHeartbeat()
        } catch (e: AuthSessionExpiredException) {
            shouldReconnect.set(false)
            vault.clearSession()
            activeSession = null
            _connectionState.value = WsConnectionState.AuthRequired(e.message ?: "Сессия Nios ID истекла")
        } catch (_: Exception) {
            handleDisconnect()
        }
    }

    private suspend fun renewMessengerSession(session: StoredSession) = refreshMutex.withLock {
        val oauthToken = authClient.mintNativeOAuthAccessToken(session.centralSessionToken).getOrThrow()
        val res = sendRawRequest(
            action = "login_nios_id",
            payload = buildJsonObject {
                put("oauth_access_token", oauthToken)
                put("device_info", "NiosMess V3 Android")
            },
            includeToken = false,
        ).getOrThrow()

        val login = json.decodeFromJsonElement<WsLoginNiosIdResult>(res)
        val updated = session.copy(
            messengerToken = login.accessToken,
            userId = login.userId,
            niosId = login.niosId ?: session.niosId,
            username = login.username.ifBlank { session.username },
            displayName = login.displayName.ifBlank { session.displayName },
        )
        activeSession = updated
        vault.saveSession(updated)
    }

    private suspend fun ensureDeviceKeysAndE2ee() {
        val session = getCurrentSession() ?: return
        val userId = session.userId ?: return

        var identity = session.identity
        if (identity == null) {
            val mat = NiosCryptoEngine.newIdentity(userId)
            identity = StoredIdentityKeys(
                epoch = mat.epoch,
                dhPrivateB64 = mat.dhPrivateB64,
                dhPublicB64 = mat.dhPublicB64,
                edSeedB64 = mat.edSeedB64,
                edPublicB64 = mat.edPublicB64,
                backupKeyB64 = mat.backupKeyB64,
                backupB64 = mat.backupB64,
                registerSignatureB64 = mat.registerSignatureB64,
                registeredOnServer = false,
            )
            val updated = session.copy(identity = identity)
            activeSession = updated
            vault.saveSession(updated)
        }

        // Publish device public key & capabilities
        sendRawRequest(
            action = "set_public_key",
            payload = buildJsonObject {
                put("public_key", identity.dhPublicB64)
                put("secret_protocol_version", 2)
                putJsonArray("stream_protocol_versions") { add(JsonPrimitive(1)) }
            },
            includeToken = true,
        )

        // Check / register ordinary_e2ee identity
        val statusRes = sendRawRequest(
            action = "ordinary_e2ee",
            payload = buildJsonObject { put("op", "status") },
            includeToken = true,
        )
        val status = statusRes.getOrNull()?.let {
            runCatching { json.decodeFromJsonElement<OrdinaryE2eeStatusDto>(it) }.getOrNull()
        }
        if (status?.identity == null && !identity.registeredOnServer) {
            val regRes = sendRawRequest(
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
            )
            if (regRes.isSuccess) {
                val updated = (activeSession ?: session).copy(
                    identity = identity.copy(registeredOnServer = true),
                )
                activeSession = updated
                vault.saveSession(updated)
            }
        }
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && webSocket != null) {
                delay(35_000L)
                sendRawRequest("ping", JsonObject(emptyMap()), includeToken = true)
            }
        }
    }

    suspend fun request(
        action: String,
        payload: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long = 15_000L,
    ): Result<JsonElement> {
        val first = sendRawRequest(action, payload, includeToken = true, timeoutMs = timeoutMs)
        if (first.isFailure && isSessionExpiredError(first.exceptionOrNull()?.message)) {
            val session = getCurrentSession() ?: return first
            return try {
                renewMessengerSession(session)
                sendRawRequest(action, payload, includeToken = true, timeoutMs = timeoutMs)
            } catch (e: AuthSessionExpiredException) {
                shouldReconnect.set(false)
                vault.clearSession()
                activeSession = null
                _connectionState.value = WsConnectionState.AuthRequired(e.message ?: "Сессия Nios ID истекла")
                Result.failure(e)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        return first
    }

    private suspend fun sendRawRequest(
        action: String,
        payload: JsonObject,
        includeToken: Boolean,
        timeoutMs: Long = 15_000L,
    ): Result<JsonElement> {
        val socket = webSocket ?: return Result.failure(WsActionException(action, "Нет соединения"))
        val key = transportKeyB64 ?: return Result.failure(WsActionException(action, "Рукопожатие не завершено"))
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Result<JsonElement>>()
        pending[reqId] = deferred

        val envelope = WsRequestEnvelope(
            action = action,
            payload = payload,
            requestId = reqId,
            token = if (includeToken) activeSession?.messengerToken else null,
            messageId = UUID.randomUUID().toString(),
        )

        val encrypted = runCatching {
            NiosCryptoEngine.encryptFrame(key, json.encodeToString(envelope))
        }.getOrElse {
            pending.remove(reqId)
            return Result.failure(it)
        }

        if (!socket.send(encrypted)) {
            pending.remove(reqId)
            return Result.failure(WsActionException(action, "Не удалось отправить кадр"))
        }

        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: Exception) {
            pending.remove(reqId)
            Result.failure(e)
        }
    }

    private fun dispatchPushEvent(action: String, payload: JsonElement, error: String?) {
        val obj = payload as? JsonObject
        when (action) {
            "new_message" -> if (obj != null) {
                runCatching { json.decodeFromJsonElement<WsMessageDto>(obj) }
                    .onSuccess { _events.tryEmit(WsPushEvent.NewMessage(it)) }
            }
            // Backend quirk #4: chat_handler emits message_edited, call_handler emits edit_message
            "message_edited", "edit_message" -> if (obj != null) {
                runCatching { json.decodeFromJsonElement<WsMessageDto>(obj) }
                    .onSuccess { _events.tryEmit(WsPushEvent.MessageEdited(it)) }
            }
            "message_deleted" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                val msgId = obj["message_id"]?.jsonPrimitive?.longOrNull
                    ?: obj["id"]?.jsonPrimitive?.longOrNull ?: return
                _events.tryEmit(WsPushEvent.MessageDeleted(chatId, msgId))
            }
            "message_reaction" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                val msgId = obj["message_id"]?.jsonPrimitive?.longOrNull ?: return
                val reactionsObj = obj["reactions"] as? JsonObject ?: return
                val reactions = reactionsObj.mapValues { it.value.jsonPrimitive.intOrNull ?: 0 }
                    .filterValues { it > 0 }
                _events.tryEmit(WsPushEvent.MessageReaction(chatId, msgId, reactions))
            }
            "chat_read" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                _events.tryEmit(WsPushEvent.ChatRead(chatId, obj["user_id"]?.jsonPrimitive?.longOrNull))
            }
            "chat_updated" -> _events.tryEmit(WsPushEvent.ChatUpdated(obj?.get("chat_id")?.jsonPrimitive?.longOrNull))
            "chat_state_changed" -> _events.tryEmit(WsPushEvent.ChatStateChanged)
            "who_writing" -> {
                val chatId = obj?.get("chat_id")?.jsonPrimitive?.longOrNull ?: return
                val userId = obj["user_id"]?.jsonPrimitive?.longOrNull ?: return
                _events.tryEmit(WsPushEvent.Typing(chatId, userId))
            }
            "user_status" -> {
                val userId = obj?.get("user_id")?.jsonPrimitive?.longOrNull ?: return
                val online = obj["is_online"]?.jsonPrimitive?.booleanOrNull ?: false
                _events.tryEmit(WsPushEvent.UserStatus(userId, online))
            }
            "region_unavailable" -> {
                val appeal = obj?.get("appeal_url")?.jsonPrimitive?.contentOrNull ?: "https://ni-os.ru/id/appeal"
                shouldReconnect.set(false)
                _connectionState.value = WsConnectionState.RegionUnavailable(appeal)
                _events.tryEmit(WsPushEvent.RegionUnavailable(appeal))
            }
            "error" -> if (isSessionExpiredError(error)) {
                scope.launch {
                    activeSession?.let { runCatching { renewMessengerSession(it) } }
                }
            }
        }
    }

    private fun failAllPending(err: Exception) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.complete(Result.failure(err))
            iterator.remove()
        }
    }

    companion object {
        internal fun isSessionExpiredError(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return "session expired" in lower ||
                "session not found" in lower ||
                "unauthorized" in lower ||
                "niosid authorization required" in lower
        }
    }
}
