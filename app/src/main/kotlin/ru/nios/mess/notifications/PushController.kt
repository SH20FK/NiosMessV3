package ru.nios.mess.notifications

import android.content.Context
import android.content.Intent
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ru.nios.mess.core.crypto.AndroidKeyStoreVault
import ru.nios.mess.core.crypto.OrdinaryMessage
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.data.NiosDatabase
import ru.nios.mess.core.data.legacyDisplayText
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsPushEvent
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class PushController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ws: NiosWsClient,
    private val vault: AndroidKeyStoreVault,
    private val db: NiosDatabase,
) {
    companion object {
        const val ACTION_OPEN = "ru.nios.mess.OPEN_PUSH"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("push_preferences", Context.MODE_PRIVATE)
    private val cards = PushCards(context)
    private val current = MutableStateFlow(PushState())
    val state = current.asStateFlow()
    private val generation = MutableStateFlow(0L)
    private var visible: Pair<Long, Long>? = null
    private var loggingOut: Long? = null
    @Volatile private var lastToken: String? = null

    internal fun start() {
        scope.launch {
            ws.events.collect { event ->
                val owner = ws.accountId ?: return@collect
                when (event) {
                    is WsPushEvent.ChatRead -> if (event.userId == owner) {
                        synchronized(this@PushController) {
                            cards.cancel(owner, event.chatId, System.currentTimeMillis())
                        }
                    }
                    is WsPushEvent.MessageDeleted -> discard(owner, event.chatId, event.messageId)
                    is WsPushEvent.MessageEdited -> discard(owner, event.message.chatId, event.message.id)
                    is WsPushEvent.NewMessage -> {
                        val m = event.message
                        if (m.isDeleted || m.editedAt != null) {
                            discard(owner, m.chatId, m.id)
                        } else if (m.senderId != owner) {
                            try {
                                receive(PushEvent(owner, m.chatId, m.id, m.senderId,
                                    packet = m.e2eeContent, replyId = m.replyToId,
                                    expiresAt = m.expiresAt,
                                    plainText = m.content.takeUnless { m.isE2ee }))
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* A missing local history must not stop later events. */ }
                        }
                    }
                    else -> Unit
                }
            }
        }
        scope.launch {
            val muted = db.chatDao().observeMutedIds().map { it.toSet() }.distinctUntilChanged()
            combine(ws.connectionState, generation, muted) { connection, version, ids ->
                Triple(connection, version, ids)
            }.collectLatest { (connection, version, ids) ->
                val owner = bind(connection) ?: return@collectLatest
                synchronized(this@PushController) { ids.forEach { cards.cancel(owner, it) } }
                if (connection == WsConnectionState.Connected) sync(owner, version, ids)
            }
        }
    }

    private fun settings(owner: Long): PushSettings = runCatching {
        Json.decodeFromString<PushSettings>(prefs.getString("settings.$owner", null) ?: "{}")
    }.getOrDefault(PushSettings())

    @Synchronized
    private fun discard(owner: Long, chat: Long, message: Long) {
        if (ws.accountId == owner && owner != loggingOut) cards.discard(owner, chat, message)
    }

    @Synchronized
    private fun bind(connection: WsConnectionState): Long? {
        val owner = ws.accountId
        if (owner == null || connection is WsConnectionState.AuthRequired ||
            connection is WsConnectionState.RegionUnavailable) {
            if (owner == null) loggingOut = null
            // A cold FCM process has no websocket. The saved account still owns its cards.
            if (connection is WsConnectionState.AuthRequired || connection is WsConnectionState.RegionUnavailable) {
                prefs.edit().remove("owner").apply()
                cards.clear()
            }
            current.value = PushState(permitted = cards.permitted())
            return null
        }
        if (loggingOut == owner) return null
        if (prefs.getLong("owner", 0) != owner) {
            cards.clear()
            visible = null
            prefs.edit().putLong("owner", owner).apply()
        }
        val config = settings(owner)
        val permitted = cards.permitted()
        val status = when {
            !config.enabled || !permitted -> PushStatus.Disabled
            firebase() == null -> PushStatus.LocalOnly
            else -> PushStatus.Waiting
        }
        current.value = PushState(owner, config, permitted, status)
        return owner
    }

    @Synchronized
    fun update(owner: Long, settings: PushSettings) {
        if (ws.accountId != owner || current.value.owner != owner || owner == loggingOut) return
        val old = current.value.settings
        prefs.edit().putString("settings.$owner", Json.encodeToString(settings)).apply()
        if (!settings.enabled || (old.preview && !settings.preview) || (old.direct && !settings.direct) ||
            (old.groups && !settings.groups) || (old.channels && !settings.channels) ||
            (old.activity && !settings.activity)) cards.clear(keepHistory = true)
        current.value = current.value.copy(settings = settings, permitted = cards.permitted())
        retry()
    }

    @Synchronized
    fun refreshPermission() {
        val granted = cards.permitted()
        if (granted != current.value.permitted || current.value.status == PushStatus.Failed) {
            if (!granted) cards.clear(keepHistory = true)
            current.value = current.value.copy(permitted = granted)
            retry()
        }
    }

    fun retry() = generation.update { it + 1 }

    @Synchronized
    fun visibleChat(owner: Long, chatId: Long?) {
        if (chatId == null) {
            if (visible?.first == owner) visible = null
        } else if (owner == ws.accountId && owner != loggingOut) {
            visible = owner to chatId
            cards.cancel(owner, chatId, System.currentTimeMillis(), keepTap = true)
        }
    }

    @Synchronized
    fun consumeRoute(intent: Intent, owner: Long): PushRoute? {
        if (owner != ws.accountId || owner == loggingOut || owner != prefs.getLong("owner", 0)) return null
        return cards.consume(intent, owner)
    }

    private fun firebase() = runCatching {
        FirebaseApp.getInstance()
        FirebaseMessaging.getInstance()
    }.getOrNull()

    internal fun tokenChanged(token: String) {
        lastToken = token
        retry()
    }

    private suspend fun token(client: FirebaseMessaging): String? = withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine { continuation ->
            client.token.addOnCompleteListener { result ->
                continuation.resume(if (result.isSuccessful) result.result else null)
            }
        }
    }

    private suspend fun sync(owner: Long, version: Long, muted: Set<Long>) {
        val client = firebase() ?: return
        val config = state.value.settings
        val registering = config.enabled && cards.permitted()
        if (!registering && prefs.getLong("tokenOwner", 0) != owner) return
        fun valid() = version == generation.value && state.value.owner == owner &&
            ws.accountId == owner && ws.connectionState.value == WsConnectionState.Connected
        if (registering && valid()) current.update { it.copy(status = PushStatus.Registering) }
        repeat(3) { attempt ->
            if (attempt > 0) delay(attempt * 2_000L)
            if (!valid()) return
            try {
                val token = token(client)?.takeIf { it.isNotBlank() } ?: return@repeat
                if (!valid()) return
                lastToken = token
                if (!registering) {
                    if (unregister(owner, token)) return
                } else {
                    // Track even ambiguous requests, so a disable during registration revokes them.
                    prefs.edit().putLong("tokenOwner", owner).apply()
                    val payload = config.registration(token, Locale.getDefault().language, muted)
                    if (!valid()) return
                    if (ws.request("register_fcm_token", payload).isSuccess) {
                        synchronized(this) {
                            if (valid()) current.value = current.value.copy(status = PushStatus.Registered)
                        }
                        return
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Retry without logging device identifiers. */ }
        }
        synchronized(this) {
            if (valid()) current.value = current.value.copy(status = PushStatus.Failed)
        }
    }

    private suspend fun unregister(owner: Long, token: String): Boolean {
        if (ws.accountId != owner) return false
        val result = ws.request("unregister_fcm_token", buildJsonObject { put("fcm_token", token) }, 2_000L)
        if (result.isFailure) return false
        synchronized(this) {
            if (prefs.getLong("tokenOwner", 0) == owner) prefs.edit().remove("tokenOwner").apply()
        }
        return true
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        val owner = ws.accountId ?: state.value.owner ?: return@withContext
        synchronized(this@PushController) {
            loggingOut = owner
            visible = null
            current.value = PushState()
            prefs.edit().remove("owner").apply()
            cards.clear()
            retry()
        }
        if (prefs.getLong("tokenOwner", 0) == owner && ws.connectionState.value == WsConnectionState.Connected) {
            withTimeoutOrNull(2_500L) {
                try {
                    val token = lastToken ?: firebase()?.let { token(it) }
                    if (token != null) unregister(owner, token)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Local sign-out must still complete offline. */ }
            }
        }
        Unit
    }

    private fun owns(owner: Long) = prefs.getLong("owner", 0) == owner && owner != loggingOut &&
        (ws.accountId == null || ws.accountId == owner)

    internal suspend fun receive(event: PushEvent) {
        val owner = event.owner
        val config = synchronized(this) {
            if (!owns(owner) || cards.discarded(event)) return
            if (event.read) {
                cards.cancel(owner, event.chatId, event.created)
                return
            }
            if (event.expires <= System.currentTimeMillis()) {
                if (event.messageId > 0) cards.discard(owner, event.chatId, event.messageId)
                return
            }
            settings(owner)
        }
        if (!config.enabled || event.sender == owner || !cards.permitted()) return
        val session = ws.getCurrentSession() ?: vault.loadSession() ?: return
        if (session.userId != owner || session.messengerToken.isNullOrBlank()) return
        val chat = if (event.chatId > 0) db.chatDao().observeById(event.chatId).first() else null
        fun allowed() = event.allowed(config, chat?.chatType, chat?.notificationsMuted == true,
            visible == (owner to event.chatId))
        val preview = if (event.canPreview(config, chat?.isSecret) &&
            synchronized(this) { owns(owner) && allowed() }) {
            preview(event, session)?.let { legacyDisplayText(it) }
        } else null
        synchronized(this) {
            if (owns(owner) && config == settings(owner)) cards.deliver(event, allowed(), config.sound, preview)
        }
    }

    /** Never trust a push-supplied signing key or fetch one from the network on cold delivery. */
    private suspend fun preview(event: PushEvent, session: StoredSession): String? {
        val raw = event.packet ?: return event.plainText
        val sender = event.sender ?: return null
        return try {
            val packet = OrdinaryMessage(raw, event.chatId, sender, event.replyId, null)
            val key = session.decryptionKey(packet.recipientEpoch(event.owner)) ?: return null
            val peer = db.peerIdentityDao().get(sender)?.takeIf { it.epoch == packet.senderEpoch } ?: return null
            val body = packet.openBody(event.owner, key, peer.edPublicB64)
            body.text.ifBlank {
                when {
                    body.sticker != null -> "Стикер"
                    body.attachment?.mediaKind == "voice" -> "Голосовое сообщение"
                    body.attachment != null -> "Вложение"
                    else -> "Новое сообщение"
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
}
