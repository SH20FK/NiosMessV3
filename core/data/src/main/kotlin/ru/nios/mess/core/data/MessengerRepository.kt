package ru.nios.mess.core.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
import ru.nios.mess.core.crypto.NiosCryptoEngine
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.crypto.PendingMessage
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.OrdinaryE2eeChatStatusDto
import ru.nios.mess.core.network.WsChatDto
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsMessageDto
import ru.nios.mess.core.network.WsPushEvent
import ru.nios.mess.core.network.WsSessionItemDto
import ru.nios.mess.core.network.WsUserSummaryDto
import uniffi.nios_crypto.PeerPublicIdentity
import uniffi.nios_crypto.SealMessageRequest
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

    private val _typingByChat = MutableStateFlow<Map<Long, Set<Long>>>(emptyMap())
    val typingByChat: StateFlow<Map<Long, Set<Long>>> = _typingByChat.asStateFlow()

    val connectionState: StateFlow<WsConnectionState> = wsClient.connectionState

    init {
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

    suspend fun saveOutbox(owner: Long, messages: List<PendingMessage>) {
        check(wsClient.accountId == owner)
        vault.saveOutbox(owner, messages)
    }

    suspend fun refreshChats(): Result<Unit> = runCatching {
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
        val entities = list.map { dto -> dto.toEntity(session) }
        chatDao.upsertAll(entities)
    }

    suspend fun refreshHistory(chatId: Long, pageSize: Int = 80, before: Long? = null): Result<Long?> = runCatching {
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
        val entities = rawList.mapNotNull {
            runCatching { json.decodeFromJsonElement<WsMessageDto>(it) }.getOrNull()
        }.map { dto -> dto.toEntity(session) }

        messageDao.upsertAll(entities)
        entities.minOfOrNull { it.id }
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
            val identity = checkNotNull(session.identity)
            val peerIdentity = status.peer?.let {
                peerDao.upsert(
                    PeerIdentityEntity(
                        userId = it.userId,
                        epoch = it.epoch,
                        dhPublicB64 = it.dh,
                        edPublicB64 = it.ed,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                PeerPublicIdentity(userId = it.userId, epoch = it.epoch, dhPublicB64 = it.dh)
            }
            val sealed = NiosCryptoEngine.sealMessage(
                SealMessageRequest(
                    chatId = chatId,
                    senderId = ownUserId,
                    senderEpoch = identity.epoch,
                    senderDhPublicB64 = identity.dhPublicB64,
                    senderEdSeedB64 = identity.edSeedB64,
                    peer = peerIdentity,
                    replyToId = replyToId,
                    editId = null,
                    plaintext = trimmed,
                ),
            )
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

        val el = wsClient.request("send_message", payload).getOrThrow()
        val dto = json.decodeFromJsonElement<WsMessageDto>(el)
        val entity = dto.toEntity(session).let {
            if (it.isE2ee && !it.e2eeDecrypted) it.copy(text = trimmed, e2eeDecrypted = true) else it
        }
        messageDao.upsert(entity)
        scope.launch { refreshChats() }
        entity
    }

    suspend fun deleteMessage(messageId: Long): Result<Unit> = runCatching {
        wsClient.request("delete_message", buildJsonObject { put("message_id", messageId) }).getOrThrow()
        messageDao.markDeleted(messageId)
    }

    suspend fun react(messageId: Long, emoji: String): Result<Unit> = runCatching {
        wsClient.request(
            "react",
            buildJsonObject {
                put("message_id", messageId)
                put("emoji", emoji)
            },
        ).getOrThrow()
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

    suspend fun search(query: String): Result<SearchResults> = runCatching {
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

    suspend fun getChatSecurity(chatId: Long): Result<ChatSecurityInfo> = runCatching {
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
            ownFingerprint = status.own?.let { NiosCryptoEngine.fingerprint(it.dh, it.ed) },
            peerFingerprint = status.peer?.let { NiosCryptoEngine.fingerprint(it.dh, it.ed) },
        )
    }

    suspend fun getMe(): Result<WsUserSummaryDto> = runCatching {
        val el = wsClient.request("me_info").getOrThrow()
        json.decodeFromJsonElement<WsUserSummaryDto>(el)
    }

    suspend fun listSessions(): Result<List<WsSessionItemDto>> = runCatching {
        val el = wsClient.request("list_sessions").getOrThrow()
        json.decodeFromJsonElement<List<WsSessionItemDto>>(el)
    }

    suspend fun kickSession(sessionId: Long): Result<Unit> = runCatching {
        wsClient.request("kick_session", buildJsonObject { put("session_id", sessionId) }).getOrThrow()
    }

    suspend fun getDeviceKeyFingerprint(): String? {
        val id = wsClient.getCurrentSession()?.identity ?: return null
        return NiosCryptoEngine.fingerprint(id.dhPublicB64, id.edPublicB64)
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
        _typingByChat.value = emptyMap()
        chatDao.clearAll()
        messageDao.clearAll()
        peerDao.clearAll()
    }

    private suspend fun handlePushEvent(event: WsPushEvent) {
        val session = wsClient.getCurrentSession()
        when (event) {
            is WsPushEvent.NewMessage -> {
                messageDao.upsert(event.message.toEntity(session))
                refreshChats()
            }
            is WsPushEvent.MessageEdited -> {
                messageDao.upsert(event.message.toEntity(session))
                refreshChats()
            }
            is WsPushEvent.MessageDeleted -> {
                messageDao.markDeleted(event.messageId)
                refreshChats()
            }
            is WsPushEvent.MessageReaction -> {
                messageDao.updateReactions(event.messageId, json.encodeToString(event.reactions))
            }
            is WsPushEvent.ChatRead -> refreshChats()
            is WsPushEvent.ChatUpdated -> refreshChats()
            WsPushEvent.ChatStateChanged -> refreshChats()
            is WsPushEvent.UserStatus -> chatDao.setPartnerOnline(event.userId, event.isOnline)
            is WsPushEvent.Typing -> {
                val current = _typingByChat.value.toMutableMap()
                val set = current[event.chatId].orEmpty().toMutableSet()
                set.add(event.userId)
                current[event.chatId] = set
                _typingByChat.value = current
                scope.launch {
                    kotlinx.coroutines.delay(4_000L)
                    val updated = _typingByChat.value.toMutableMap()
                    val s = updated[event.chatId]?.toMutableSet() ?: return@launch
                    s.remove(event.userId)
                    if (s.isEmpty()) updated.remove(event.chatId) else updated[event.chatId] = s
                    _typingByChat.value = updated
                }
            }
            is WsPushEvent.RegionUnavailable -> Unit
        }
    }

    private fun WsChatDto.toEntity(session: StoredSession?): ChatEntity {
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

    private fun WsMessageDto.toEntity(session: StoredSession?): MessageEntity {
        val decrypted = if (isE2ee) decryptE2eeText(this, session) else null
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

    private fun decryptE2eeText(dto: WsMessageDto, session: StoredSession?): String? {
        val raw = dto.e2eeContent ?: return null
        val identity = session?.identity ?: return null
        val ownUserId = session.userId ?: return null
        return runCatching {
            NiosCryptoEngine.openMessage(
                e2eeContentB64 = raw,
                ownUserId = ownUserId,
                ownDhPrivateB64 = identity.dhPrivateB64,
                expectedSenderEdB64 = null,
            ).plaintext
        }.getOrNull()
    }
}
