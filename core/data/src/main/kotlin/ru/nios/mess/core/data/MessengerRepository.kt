package ru.nios.mess.core.data

import androidx.room.withTransaction
import ru.nios.mess.core.network.messageAction
import ru.nios.mess.core.network.ReactionUpdate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import ru.nios.mess.core.crypto.AndroidKeyStoreVault
import ru.nios.mess.core.crypto.OrdinaryIdentity
import ru.nios.mess.core.crypto.OrdinaryMessage
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.crypto.PendingMessage
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.OrdinaryE2eeChatStatusDto
import ru.nios.mess.core.network.OrdinaryE2eeIdentityDto
import ru.nios.mess.core.network.publicIdentity
import ru.nios.mess.core.network.WsChatDto
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsMessageDto
import ru.nios.mess.core.network.WsPushEvent
import ru.nios.mess.core.network.WsSessionItemDto
import ru.nios.mess.core.network.PrivacyRuleDto
import ru.nios.mess.core.network.PrivacySettingsDto
import ru.nios.mess.core.network.WsUserSummaryDto
import java.time.Instant

data class ChatSecurityInfo(
    val eligible: Boolean,
    val required: Boolean,
    val ownEpoch: String?,
    val peerEpoch: String?,
    val ownFingerprint: String?,
    val peerFingerprint: String?,
)

data class MessageHit(val id: Long, val chatId: Long, val title: String, val text: String)
data class SearchResults(
    val users: List<WsChatDto> = emptyList(),
    val chats: List<WsChatDto> = emptyList(),
    val messages: List<MessageHit> = emptyList(),
)

class MessengerRepository(
    private val wsClient: NiosWsClient,
    private val database: NiosDatabase,
    private val vault: AndroidKeyStoreVault,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val chatDao = database.chatDao()
    private val messageDao = database.messageDao()
    private val peerDao = database.peerIdentityDao()

    private val inboxUpdates = Channel<Unit>(Channel.CONFLATED)
    private val refreshLock = Mutex()
    private val typingExpiry = java.util.concurrent.ConcurrentHashMap<Pair<Long, Long>, kotlinx.coroutines.Job>()

    private fun scheduleInboxRefresh() { inboxUpdates.trySend(Unit) }

    private val _typingByChat = MutableStateFlow<Map<Long, Set<Long>>>(emptyMap())
    val typingByChat: StateFlow<Map<Long, Set<Long>>> = _typingByChat.asStateFlow()

    val connectionState: StateFlow<WsConnectionState> = wsClient.connectionState

    init {
        scope.launch {
            for (event in inboxUpdates) {
                if (wsClient.connectionState.value == WsConnectionState.Connected) refreshChats()
            }
        }
        scope.launch {
            wsClient.events.collect { event -> handlePushEvent(event) }
        }
        scope.launch {
            wsClient.connectionState.collect { state ->
                if (state == WsConnectionState.Connected) {
                    refreshChats()
                }
            }
        }
    }

    fun observeChats(): Flow<List<ChatEntity>> = chatDao.observeAll()

    fun observeChat(chatId: Long): Flow<ChatEntity?> = chatDao.observeById(chatId)

    fun observeMessages(chatId: Long): Flow<List<MessageEntity>> = messageDao.observeByChat(chatId)

    fun parseReactions(jsonStr: String): Map<String, Int> =
        runCatching { json.decodeFromString<Map<String, Int>>(jsonStr) }.getOrDefault(emptyMap())

    suspend fun getCurrentUserId(): Long? = wsClient.getCurrentSession()?.userId

    suspend fun loadOutbox(owner: Long) = vault.loadOutbox(owner)

    suspend fun loadDrafts(owner: Long) = vault.loadDrafts(owner)

    suspend fun saveDrafts(owner: Long, drafts: Map<Long, ru.nios.mess.core.crypto.ChatDraft>) {
        check(wsClient.accountId == owner)
        vault.saveDrafts(owner, drafts)
    }

    suspend fun saveOutbox(owner: Long, messages: List<PendingMessage>) {
        check(wsClient.accountId == owner)
        vault.saveOutbox(owner, messages)
    }

    // A cached websocket response can resume on Main. Decode, open envelopes and map pages off the UI thread.
    private suspend fun <T> onWorker(action: suspend () -> T): Result<T> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            try { Result.success(action()) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }

    suspend fun refreshChats(): Result<Unit> = refreshLock.withLock { refreshInbox() }

    private suspend fun refreshInbox(): Result<Unit> = onWorker {
        val account = checkNotNull(wsClient.accountId)
        val el = wsClient.request(
            action = "list_chats",
            payload = buildJsonObject { put("include_topics", false) },
        ).getOrThrow()

        val list = when (el) {
            is JsonArray -> el.mapNotNull { runCatching { json.decodeFromJsonElement<WsChatDto>(it) }.getOrNull() }
            is JsonObject -> el["chats"]?.jsonArray?.mapNotNull {
                runCatching { json.decodeFromJsonElement<WsChatDto>(it) }.getOrNull()
            }.orEmpty()
            else -> emptyList()
        }

        val session = wsClient.getCurrentSession()
        // Bound first-use identity lookups and never verify a page of signatures on the UI thread.
        val entities = withContext(Dispatchers.Default) {
            val slots = Semaphore(6)
            list.map { dto -> async { slots.withPermit { dto.toEntity(session) } } }.awaitAll()
        }
        check(session === wsClient.getCurrentSession())
        check(account == wsClient.accountId)
        chatDao.upsertAll(entities)
    }

    suspend fun refreshHistory(chatId: Long, pageSize: Int = 80, before: Long? = null): Result<Long?> = onWorker {
        val account = checkNotNull(wsClient.accountId)
        val el = wsClient.request(
            action = "history",
            payload = buildJsonObject {
                put("chat_id", chatId)
                put("page", 1)
                put("page_size", pageSize)
                if (before != null) put("before_id", before)
            },
        ).getOrThrow()

        val rawList = when (el) {
            is JsonArray -> el
            is JsonObject -> el["messages"]?.jsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val session = wsClient.getCurrentSession()
        val entities = withContext(Dispatchers.Default) {
            val signers = mutableMapOf<Pair<Long, String>, String?>()
            rawList.mapNotNull {
                runCatching { json.decodeFromJsonElement<WsMessageDto>(it) }.getOrNull()
            }.filter { it.chatId == chatId }.map { dto -> dto.toEntity(session, signers) }
        }
        check(session === wsClient.getCurrentSession())
        check(account == wsClient.accountId)
        messageDao.upsertAll(entities)
        entities.minOfOrNull { it.id }
    }

    // Room stores display text. Re-fetch older locked pages after enrolling this phone.
    suspend fun recoverHistory(chatId: Long, before: Long) {
        val session = wsClient.getCurrentSession() ?: return
        if (session.identity?.registeredOnServer != true) return
        var cursor = before
        val ids = messageDao.lockedBefore(chatId, before)
        for (id in ids) {
            if (session !== wsClient.getCurrentSession()) break
            if (id >= cursor) continue
            cursor = refreshHistory(chatId, before = id + 1).getOrNull() ?: break
            if (cursor > id) break
        }
    }

    suspend fun markRead(chatId: Long): Result<Unit> = runCatching {
        wsClient.request("mark_read", buildJsonObject { put("chat_id", chatId) }).getOrThrow()
        chatDao.clearUnread(chatId)
    }

    suspend fun sendTyping(chatId: Long) {
        wsClient.request("im_writing", buildJsonObject { put("chat_id", chatId) })
    }

    suspend fun sendTextMessage(
        chatId: Long,
        text: String,
        replyToId: Long? = null,
    ): Result<MessageEntity> = runCatching {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "Сообщение не может быть пустым" }

        val session = wsClient.getCurrentSession() ?: error("Сессия не найдена")
        val ownUserId = session.userId ?: error("ID пользователя не определён")

        // Check ordinary E2EE status for this chat
        val e2eeStatus = wsClient.request(
            action = "ordinary_e2ee",
            payload = buildJsonObject {
                put("op", "chat")
                put("chat_id", chatId)
            },
        ).getOrThrow().jsonObject
        requireNotNull(e2eeStatus["required"]?.jsonPrimitive?.booleanOrNull)
        val status = json.decodeFromJsonElement<OrdinaryE2eeChatStatusDto>(e2eeStatus)
        val payload = if (status.required) {
            val identity = session.identity
            val own = status.own?.publicIdentity()
            check(identity != null && identity.registeredOnServer &&
                own != null && own.userId == ownUserId && own.matches(identity)
            ) { "Восстановите ключи переписки в настройках." }
            val peer = requireNotNull(status.peer).publicIdentity()
            if (peer.userId != ownUserId) {
                val cached = peerDao.get(peer.userId)
                if (cached?.epoch == peer.epoch) {
                    check(peer.ed == cached.edPublicB64 && peer.dh == cached.dhPublicB64)
                } else {
                    peerDao.upsert(PeerIdentityEntity(
                        peer.userId, peer.epoch, peer.dh, peer.ed, System.currentTimeMillis(),
                    ))
                }
            }
            val sealed = withContext(Dispatchers.Default) {
                OrdinaryMessage.seal(chatId, ownUserId, identity, peer, replyToId, trimmed)
            }
            buildJsonObject {
                put("chat_id", chatId)
                put("e2ee_content", sealed)
                if (replyToId != null) put("reply_to_id", replyToId)
            }
        } else {
            buildJsonObject {
                put("chat_id", chatId)
                put("content", trimmed)
                if (replyToId != null) put("reply_to_id", replyToId)
            }
        }

        check(session === wsClient.getCurrentSession())
        val el = wsClient.request("send_message", payload).getOrThrow()
        val dto = json.decodeFromJsonElement<WsMessageDto>(el)
        val entity = withContext(Dispatchers.Default) {
            dto.toEntity(session)
        }.let {
            if (dto.e2eeContent == null && it.isE2ee && it.senderId == ownUserId && it.chatId == chatId) {
                it.copy(text = trimmed, e2eeDecrypted = true)
            } else it
        }
        messageDao.upsert(entity)
        scheduleInboxRefresh()
        entity
    }

    suspend fun deleteMessage(chatId: Long, messageId: Long): Result<Unit> = runCatching {
        wsClient.request("delete_message", messageAction(chatId, messageId)).getOrThrow()
        messageDao.markDeleted(messageId)
        scheduleInboxRefresh()
    }

    suspend fun react(chatId: Long, messageId: Long, emoji: String): Result<Unit> = runCatching {
        val result = wsClient.request("react", messageAction(chatId, messageId, emoji)).getOrThrow()
        applyReaction(chatId, messageId, checkNotNull(ReactionUpdate.parse(result.jsonObject)))
    }

    private suspend fun applyReaction(chatId: Long, messageId: Long, update: ReactionUpdate) {
        database.withTransaction {
            val current = messageDao.reactions(chatId, messageId) ?: return@withTransaction
            val counts = update.applyTo(parseReactions(current))
            messageDao.updateReactions(messageId, json.encodeToString(counts))
        }
    }

    suspend fun setChatState(
        chatId: Long,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        muted: Boolean? = null,
    ): Result<Unit> = runCatching {
        wsClient.request(
            "set_chat_state",
            buildJsonObject {
                putJsonArray("chat_ids") { add(kotlinx.serialization.json.JsonPrimitive(chatId)) }
                if (pinned != null) put("pinned", pinned)
                if (archived != null) put("archived", archived)
                if (muted != null) put("muted", muted)
            },
        ).getOrThrow()
        if (pinned != null) chatDao.setPinned(chatId, pinned)
        if (archived != null) chatDao.setArchived(chatId, archived)
        refreshChats()
    }

    suspend fun openDirect(username: String): Result<Long> = runCatching {
        val clean = username.trim().removePrefix("@")
        val el = wsClient.request(
            "open_direct",
            buildJsonObject { put("username", clean) },
        ).getOrThrow()
        val chatId = el.jsonObject["chat_id"]?.jsonPrimitive?.longOrNull
            ?: error("Сервер не вернул chat_id")
        refreshChats()
        chatId
    }

    suspend fun openSavedMessages(): Result<Long> = runCatching {
        val el = wsClient.request("open_saved_messages").getOrThrow()
        val chatId = el.jsonObject["chat_id"]?.jsonPrimitive?.longOrNull
            ?: el.jsonObject["id"]?.jsonPrimitive?.longOrNull
            ?: error("Не удалось открыть Избранное")
        refreshChats()
        chatId
    }

    suspend fun search(query: String): Result<SearchResults> = onWorker {
        val el = wsClient.request(
            "search",
            buildJsonObject { put("q", query.trim()) },
        ).getOrThrow()
        val data = el.jsonObject
        val users = data["users"]?.jsonArray.orEmpty().mapNotNull { item ->
            val obj = item.jsonObject
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val username = obj["username"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull ?: username
            WsChatDto(
                id = id,
                chatType = "direct",
                name = displayName,
                username = username,
                avatarUrl = obj["avatar_url"]?.jsonPrimitive?.contentOrNull,
                partnerUserId = id,
            )
        }
        val chats = data["chats"]?.jsonArray.orEmpty().mapNotNull {
            runCatching { json.decodeFromJsonElement<WsChatDto>(it) }.getOrNull()
        }
        val messages = data["messages"]?.jsonArray.orEmpty().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            MessageHit(
                (obj["message_id"] ?: obj["id"])?.jsonPrimitive?.longOrNull ?: return@mapNotNull null,
                obj["chat_id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null,
                obj["chat_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                (obj["content"] ?: obj["text"] ?: obj["snippet"])?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
        SearchResults(users, chats, messages)
    }

    suspend fun updateProfile(name: String, bio: String): Result<WsUserSummaryDto> = runCatching {
        require(name.isNotBlank() && name.length <= 128 && bio.length <= 2000)
        val el = wsClient.request("update_profile", buildJsonObject {
            put("display_name", name)
            put("bio", bio)
        }).getOrThrow()
        json.decodeFromJsonElement<WsUserSummaryDto>(el)
    }

    suspend fun renameUser(username: String): Result<WsUserSummaryDto> = onWorker {
        val el = wsClient.request("update_profile", buildJsonObject {
            put("username", username)
        }).getOrThrow()
        json.decodeFromJsonElement<WsUserSummaryDto>(el)
    }

    suspend fun uploadAvatar(jpeg: ByteArray): Result<String> = onWorker {
        require(jpeg.size in 1..524_288)
        val el = wsClient.request("upload_avatar", buildJsonObject {
            put("filename", "avatar.jpg")
            put("data_base64", java.util.Base64.getEncoder().encodeToString(jpeg))
        }, timeoutMs = 45_000L).getOrThrow()
        requireNotNull(el.jsonObject["avatar_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() })
    }

    suspend fun getChatSecurity(chatId: Long): Result<ChatSecurityInfo> = onWorker {
        val el = wsClient.request(
            "ordinary_e2ee",
            buildJsonObject {
                put("op", "chat")
                put("chat_id", chatId)
            },
        ).getOrThrow()
        val status = json.decodeFromJsonElement<OrdinaryE2eeChatStatusDto>(el)
        ChatSecurityInfo(
            eligible = status.eligible,
            required = status.required,
            ownEpoch = status.own?.epoch,
            peerEpoch = status.peer?.epoch,
            ownFingerprint = status.own?.publicIdentity()?.fingerprint(),
            peerFingerprint = status.peer?.publicIdentity()?.fingerprint(),
        )
    }

    suspend fun getMe(): Result<WsUserSummaryDto> = runCatching {
        val el = wsClient.request("me_info").getOrThrow()
        json.decodeFromJsonElement<WsUserSummaryDto>(el)
    }

    suspend fun getPrivacy(): Result<PrivacySettingsDto> = onWorker {
        json.decodeFromJsonElement<PrivacySettingsDto>(wsClient.request("get_privacy").getOrThrow())
    }

    suspend fun changePrivacy(rule: PrivacyRuleDto, revision: Long): Result<Unit> = onWorker {
        wsClient.request("set_privacy", rule.changeRequest(revision)).getOrThrow()
    }

    suspend fun listSessions(): Result<List<WsSessionItemDto>> = onWorker {
        WsSessionItemDto.parseList(json, wsClient.request("list_sessions").getOrThrow())
    }

    suspend fun kickSession(sessionId: Long): Result<Unit> = runCatching {
        wsClient.request("kick_session", buildJsonObject { put("session_id", sessionId) }).getOrThrow()
    }

    suspend fun getDeviceKeyFingerprint(): String? {
        val session = wsClient.getCurrentSession() ?: return null
        val id = session.identity?.takeIf { it.registeredOnServer } ?: return null
        val owner = session.userId ?: return null
        return OrdinaryIdentity(owner, id.epoch, id.dhPublicB64, id.edPublicB64).fingerprint()
    }

    suspend fun signIn(token: String) {
        wsClient.signIn(token, onAccountChange = ::clearLocalChats)
    }

    suspend fun logout() {
        runCatching { wsClient.request("logout") }
        wsClient.disconnect(stopReconnect = true)
        vault.clearSession()
        clearLocalChats()
    }

    private suspend fun clearLocalChats() {
        vault.clearOutbox()
        vault.clearDrafts()
        typingExpiry.values.forEach { it.cancel() }
        typingExpiry.clear()
        _typingByChat.value = emptyMap()
        chatDao.clearAll()
        messageDao.clearAll()
        peerDao.clearAll()
    }

    private suspend fun handlePushEvent(event: WsPushEvent) {
        val session = wsClient.getCurrentSession()
        when (event) {
            is WsPushEvent.NewMessage -> {
                val message = event.message.toEntity(session)
                if (session !== wsClient.getCurrentSession()) return
                messageDao.upsert(message)
                scheduleInboxRefresh()
            }
            is WsPushEvent.MessageEdited -> {
                val message = event.message.toEntity(session)
                if (session !== wsClient.getCurrentSession()) return
                messageDao.upsert(message)
                scheduleInboxRefresh()
            }
            is WsPushEvent.MessageDeleted -> {
                messageDao.markDeleted(event.messageId)
                scheduleInboxRefresh()
            }
            is WsPushEvent.MessageReaction -> {
                applyReaction(event.chatId, event.messageId, event.update)
            }
            is WsPushEvent.ChatRead -> scheduleInboxRefresh()
            is WsPushEvent.ChatUpdated -> scheduleInboxRefresh()
            WsPushEvent.ChatStateChanged -> scheduleInboxRefresh()
            is WsPushEvent.UserStatus -> chatDao.setPartnerOnline(event.userId, event.isOnline)
            is WsPushEvent.Typing -> {
                val key = event.chatId to event.userId
                _typingByChat.update { it + (event.chatId to (it[event.chatId].orEmpty() + event.userId)) }
                val timeout = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    kotlinx.coroutines.delay(4_000L)
                    if (typingExpiry.remove(key, checkNotNull(coroutineContext[kotlinx.coroutines.Job]))) {
                        _typingByChat.update { map ->
                            val left = map[event.chatId].orEmpty() - event.userId
                            if (left.isEmpty()) map - event.chatId else map + (event.chatId to left)
                        }
                    }
                }
                typingExpiry.put(key, timeout)?.cancel()
                timeout.start()
            }
            is WsPushEvent.RegionUnavailable -> Unit
        }
    }

    private suspend fun WsChatDto.toEntity(session: StoredSession?): ChatEntity {
        val last = lastMessage
        val preview = when {
            last == null -> ""
            last.isDeleted -> "Сообщение удалено"
            last.isE2ee -> decryptE2eeText(last, session) ?: "Зашифрованное сообщение"
            !last.content.isNullOrBlank() -> last.content!!
            last.msgType == "voice" -> "Голосовое сообщение"
            last.msgType == "media" -> last.mediaName ?: "Медиа"
            last.msgType == "sticker" -> "Стикер"
            else -> ""
        }
        val ts = last?.sentAt?.let {
            runCatching { Instant.parse(it).toEpochMilli() }.getOrDefault(0L)
        } ?: 0L
        val displayTitle = when {
            isSaved -> "Избранное"
            name.isNotBlank() -> name
            withUser != null -> withUser!!.displayName.ifBlank { withUser!!.username }
            else -> "Чат #$id"
        }
        return ChatEntity(
            id = id,
            isSaved = isSaved,
            chatType = chatType,
            name = displayTitle,
            username = username ?: withUser?.username,
            avatarUrl = avatarUrl ?: withUser?.avatarUrl,
            lastMessagePreview = preview,
            lastMessageTime = last?.sentAt,
            lastMessageTimestamp = ts,
            unreadCount = unreadCount,
            membersCount = membersCount,
            isSecret = isSecret,
            isPinned = isPinned,
            pinnedAt = pinnedAt,
            isArchived = isArchived,
            notificationsMuted = notificationsMuted,
            isOnline = isOnline || (withUser?.isOnline == true),
            partnerUserId = withUserId ?: partnerUserId ?: withUser?.id,
        )
    }

    private suspend fun WsMessageDto.toEntity(
        session: StoredSession?,
        signers: MutableMap<Pair<Long, String>, String?> = mutableMapOf(),
    ): MessageEntity {
        val decrypted = if (isE2ee && !isDeleted) decryptE2eeText(this, session, signers) else null
        val text = when {
            isDeleted -> "Сообщение удалено"
            isE2ee -> decrypted ?: "Зашифровано ключом другой сессии"
            else -> content.orEmpty()
        }
        return MessageEntity(
            id = id,
            chatId = chatId,
            senderId = senderId,
            senderDisplayName = senderDisplayName.ifBlank { senderUsername },
            msgType = msgType,
            text = text,
            isE2ee = isE2ee,
            e2eeDecrypted = decrypted != null,
            replyToId = replyToId,
            mediaUrl = mediaUrl,
            reactionsJson = json.encodeToString(reactions),
            isDeleted = isDeleted,
            sentAt = sentAt,
            editedAt = editedAt,
        )
    }

    private suspend fun decryptE2eeText(
        dto: WsMessageDto,
        session: StoredSession?,
        signers: MutableMap<Pair<Long, String>, String?> = mutableMapOf(),
    ): String? {
        val raw = dto.e2eeContent ?: return null
        val identity = session?.identity ?: return null
        val ownUserId = session.userId ?: return null
        return runCatching {
            val message = OrdinaryMessage(
                raw, dto.chatId, dto.senderId, dto.replyToId, dto.editedAt?.let { dto.id },
            )
            val signer = if (dto.senderId == ownUserId) {
                require(message.senderEpoch == identity.epoch)
                identity.edPublicB64
            } else {
                val key = dto.senderId to message.senderEpoch
                if (key !in signers) {
                    signers[key] = runCatching { senderKey(session, key.first, key.second) }.getOrNull()
                }
                requireNotNull(signers[key])
            }
            message.open(ownUserId, identity, signer)
        }.getOrNull()
    }

    private suspend fun senderKey(session: StoredSession, sender: Long, epoch: String): String {
        val known = peerDao.get(sender)
        if (known?.epoch == epoch) return known.edPublicB64
        check(session === wsClient.getCurrentSession())
        val result = wsClient.request("ordinary_e2ee", buildJsonObject {
            put("op", "identity")
            put("user_id", sender)
            put("epoch", epoch)
        }).getOrThrow()
        val peer = json.decodeFromJsonElement<OrdinaryE2eeIdentityDto>(result).publicIdentity()
        require(peer.userId == sender && peer.epoch == epoch)
        check(session === wsClient.getCurrentSession())
        if (known == null) {
            peerDao.upsert(PeerIdentityEntity(sender, epoch, peer.dh, peer.ed, System.currentTimeMillis()))
        }
        return peer.ed
    }
}
