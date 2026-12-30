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
import kotlinx.coroutines.flow.first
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
import ru.nios.mess.core.crypto.OrdinaryBody
import ru.nios.mess.core.crypto.OrdinaryFileCrypto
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
    private val media: MediaTransport,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val chatDao = database.chatDao()
    private val messageDao = database.messageDao()
    private val historySync = HistorySync(database)
    private val peerDao = database.peerIdentityDao()

    private val removedChats = MutableStateFlow<Set<Long>>(emptySet())
    val accessLost = removedChats.asStateFlow()

    private val inboxUpdates = Channel<Unit>(Channel.CONFLATED)
    private val refreshLock = Mutex()
    private val typingExpiry = java.util.concurrent.ConcurrentHashMap<Pair<Long, Long>, kotlinx.coroutines.Job>()

    private fun scheduleInboxRefresh() { inboxUpdates.trySend(Unit) }

    private val _typingByChat = MutableStateFlow<Map<Long, Set<Long>>>(emptyMap())
    val typingByChat: StateFlow<Map<Long, Set<Long>>> = _typingByChat.asStateFlow()

    val connectionState: StateFlow<WsConnectionState> = wsClient.connectionState

    init {
        database.observeExpiry(scope)
        scope.launch {
            for (event in inboxUpdates) {
                if (wsClient.connectionState.value == WsConnectionState.Connected) refreshChats()
            }
        }
        scope.launch {
            wsClient.events.collect { event ->
                try { handlePushEvent(event) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { scheduleInboxRefresh() }
            }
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

    val draftExchange = DraftExchange(wsClient)

    suspend fun loadDrafts(owner: Long) = vault.loadDrafts(owner)

    suspend fun saveDrafts(owner: Long, drafts: Map<Long, ru.nios.mess.core.crypto.ChatDraft>) {
        check(wsClient.accountId == owner)
        vault.saveDrafts(owner, drafts)
    }

    suspend fun saveOutbox(owner: Long, messages: List<PendingMessage>, remaining: Map<Long, ru.nios.mess.core.crypto.ChatDraft>? = null) {
        check(wsClient.accountId == owner)
        vault.saveOutbox(owner, messages, remaining)
    }

    // A cached websocket response can resume on Main. Decode, open envelopes and map pages off the UI thread.
    private suspend fun <T> onWorker(action: suspend () -> T): Result<T> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            try { Result.success(action()) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }

    suspend fun refreshChats(): Result<Unit> = refreshLock.withLock { refreshInbox().map { Unit } }

    suspend fun hasAccess(chatId: Long, owner: Long): Boolean = refreshLock.withLock {
        if (owner != wsClient.accountId) return@withLock false
        val list = refreshInbox().getOrNull() ?: return@withLock false
        owner == wsClient.accountId && list.any { it.id == chatId }
    }

    private suspend fun refreshInbox(): Result<List<ChatEntity>> = onWorker {
        val session = checkNotNull(wsClient.getCurrentSession())
        val account = checkNotNull(session.userId)
        val el = wsClient.request(
            action = "list_chats",
            payload = buildJsonObject { put("include_topics", false) },
        ).getOrThrow()

        val raw = when (el) {
            is JsonArray -> el
            is JsonObject -> checkNotNull(el["chats"]).jsonArray
            else -> error("Не удалось загрузить список")
        }
        val list = raw.mapNotNull { item ->
            runCatching { json.decodeFromJsonElement<WsChatDto>(item) }.getOrNull()?.takeIf { it.id > 0 }
        }
        val live = list.mapTo(hashSetOf()) { it.id }
        // Only the documented unpaginated array is authoritative. Never purge from
        // partial objects, invalid rows, or an omission of key-bound secret chats.
        val complete = el is JsonArray && raw.size == live.size
        // Bound first-use identity lookups and never verify a page of signatures on the UI thread.
        val entities = withContext(Dispatchers.Default) {
            val slots = Semaphore(6)
            list.map { dto -> async { slots.withPermit { dto.toEntity(session) } } }.awaitAll()
        }
        check(session === wsClient.getCurrentSession())
        check(account == wsClient.accountId)
        val lost = database.withTransaction {
            check(session === wsClient.getCurrentSession() && account == wsClient.accountId)
            val absent = if (complete) chatDao.communities().filterNot(live::contains) else emptyList()
            chatDao.upsertAll(entities)
            for (id in absent) {
                chatDao.remove(id)
                messageDao.removeChat(id)
                messageDao.resetBoundary(id)
            }
            check(session === wsClient.getCurrentSession())
            absent
        }
        if (session === wsClient.getCurrentSession()) removedChats.update { (it + lost) - live }
        entities
    }

    suspend fun refreshHistory(chatId: Long, pageSize: Int = 80, before: Long? = null): Result<Long?> = onWorker {
        val session = checkNotNull(wsClient.getCurrentSession())
        val account = checkNotNull(session.userId)
        historySync.load(chatId, before, pageSize, ensureOwner = {
            check(session === wsClient.getCurrentSession() && account == wsClient.accountId)
            check(chatId !in removedChats.value)
        }) { cursor ->
            val el = wsClient.request("history", buildJsonObject {
                put("chat_id", chatId)
                put("page", 1)
                put("page_size", pageSize)
                if (cursor != null) put("before_id", cursor)
            }).getOrThrow()
            // Never prune a covered interval or advance its cursor on malformed responses.
            val raw = when (el) {
                is JsonArray -> el
                is JsonObject -> checkNotNull(el["messages"]).jsonArray
                else -> error("Не удалось прочитать историю")
            }
            withContext(Dispatchers.Default) {
                val signers = mutableMapOf<Pair<Long, String>, String?>()
                raw.map {
                    val dto = json.decodeFromJsonElement<WsMessageDto>(it)
                    check(dto.chatId == chatId)
                    dto.toEntity(session, signers)
                }
            }
        }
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

    suspend fun prepareFile(
        chatId: Long, bytes: ByteArray, name: String, mime: String?, kind: String, progress: (Float) -> Unit,
    ): Result<String> = onWorker {
        require(bytes.size in 1..MediaTransport.MAX_FILE_BYTES && kind in setOf("media", "voice"))
        val session = checkNotNull(wsClient.getCurrentSession())
        val owner = checkNotNull(session.userId)
        val chat = checkNotNull(chatDao.observeById(chatId).first())
        check(!chat.isSecret)
        val raw = wsClient.request("ordinary_e2ee", buildJsonObject {
            put("op", "chat")
            put("chat_id", chatId)
        }).getOrThrow().jsonObject
        val required = checkNotNull(raw["required"]?.jsonPrimitive?.booleanOrNull)
        val status = json.decodeFromJsonElement<OrdinaryE2eeChatStatusDto>(raw)
        val key = if (required || chat.isSaved) {
            val own = checkNotNull(session.identity)
            check(own.registeredOnServer && status.own?.publicIdentity()?.matches(own) == true)
            check(chat.isSaved || status.peer != null)
            OrdinaryFileCrypto.generateKey()
        } else null
        val clean = ChatAttachment.cleanName(name)
        val meta = ChatAttachment(clean, mime?.takeIf { it.matches(Regex("[a-zA-Z0-9!#$&^_.+-]{1,127}/[a-zA-Z0-9!#$&^_.+-]{1,127}")) },
            bytes.size.toLong(), kind, key)
        val wire = if (key == null) bytes else OrdinaryFileCrypto.encrypt(bytes, key)
        check(session === wsClient.getCurrentSession())
        val upload = media.upload(owner, wire, if (key == null) clean else "file.bin", kind, progress)
        check(session === wsClient.getCurrentSession())
        meta.copy(uploadId = upload).encode()
    }

    suspend fun downloadFile(message: MessageEntity, progress: (Float) -> Unit): ByteArray = withContext(Dispatchers.IO) {
        val session = checkNotNull(wsClient.getCurrentSession())
        val chat = checkNotNull(chatDao.observeById(message.chatId).first())
        check(!chat.isSecret && !message.isDeleted)
        val file = checkNotNull(message.fileInfo())
        check(!message.isE2ee || (message.e2eeDecrypted && file.fileKey != null))
        val bytes = media.download(checkNotNull(session.userId), checkNotNull(message.mediaUrl), progress)
        val plain = file.fileKey?.let { OrdinaryFileCrypto.decrypt(bytes, it) } ?: bytes
        check(plain.size in 1..MediaTransport.MAX_FILE_BYTES)
        check(wsClient.getCurrentSession() === session)
        check(messageDao.range(message.chatId, message.id, message.id).singleOrNull()?.isDeleted == false)
        plain
    }

    suspend fun savedStickers(owner: Long): Result<List<StickerPack>> = onWorker {
        val session = checkNotNull(wsClient.getCurrentSession())
        check(session.userId == owner)
        val data = wsClient.request("list_sticker_sets").getOrThrow().jsonObject
        check(session === wsClient.getCurrentSession())
        stickerPacks(data)
    }

    private suspend fun preparePayload(
        session: StoredSession, chatId: Long, trimmed: String, replyToId: Long?,
        file: ChatAttachment?, pending: PendingMessage?, editing: MessageEntity?, scheduled: Boolean,
        persistPacket: suspend (String) -> Unit,
    ): JsonObject {
        val ownUserId = checkNotNull(session.userId)
        val chat = checkNotNull(chatDao.observeById(chatId).first()) { "Чат недоступен" }
        check(!chat.isSecret) { "Для секретного чата нужен исходный клиент" }
        check(session === wsClient.getCurrentSession())
        if (editing != null) {
            require(editing.chatId == chatId && editing.senderId == ownUserId && !editing.isDeleted &&
                editing.msgType == "text" && editing.mediaUrl == null && (!editing.isE2ee || editing.e2eeDecrypted))
        }
        val sticker = pending?.sticker?.let { checkNotNull(ChatSticker.decode(it)) }
        if (sticker != null) require(file == null && editing == null && trimmed.isEmpty())
        val retry = pending?.sealedPacket
        if (pending != null) {
            require(pending.chatId == chatId && pending.replyTo == replyToId && pending.text.trim() == trimmed)
        }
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
        val protect = (scheduled && chat.chatType == "direct" && status.eligible) || status.required || chat.isSaved || retry != null || editing?.isE2ee == true || file?.fileKey != null
        if (protect && file != null) check(file.fileKey != null) { "Защита чата изменилась. Выберите файл заново." }
        val payload = if (protect) {
            val identity = session.identity
            val own = status.own?.publicIdentity()
            check(identity != null && identity.registeredOnServer &&
                own != null && own.userId == ownUserId && own.matches(identity)
            ) { "Восстановите ключи переписки в настройках." }
            val peer = if (chat.isSaved) own else requireNotNull(status.peer).publicIdentity()
            if (chat.isSaved) check(peer.userId == ownUserId)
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
            val sealed = if (retry != null) {
                val packet = OrdinaryMessage(retry, chatId, ownUserId, replyToId, null)
                check(packet.senderEpoch == identity.epoch && packet.recipientEpoch(peer.userId) == peer.epoch) {
                    "Ключи изменились. Проверьте историю перед повторной отправкой."
                }
                retry
            } else {
                val packet = withContext(Dispatchers.Default) {
                    OrdinaryMessage.seal(chatId, ownUserId, identity, peer, replyToId, trimmed, file?.sealedMetadata(), editing?.id, sticker?.encode())
                }
                persistPacket(packet)
                packet
            }
            buildJsonObject {
                put("chat_id", chatId)
                put("e2ee_content", sealed)
                file?.uploadId?.let { put("upload_id", it) }
                editing?.let { put("message_id", it.id) }
                if (replyToId != null) put("reply_to_id", replyToId)
            }
        } else {
            buildJsonObject {
                put("chat_id", chatId)
                if (trimmed.isNotEmpty()) put("content", trimmed)
                sticker?.let { put("sticker_id", it.id) }
                file?.uploadId?.let { put("upload_id", it) }
                editing?.let { put("message_id", it.id) }
                if (replyToId != null) put("reply_to_id", replyToId)
            }
        }

        check(session === wsClient.getCurrentSession())
        return payload
    }

    suspend fun schedule(
        chatId: Long, text: String, replyToId: Long?, attempt: ScheduleAttempt,
    ): Result<Unit> = onWorker {
        val session = checkNotNull(wsClient.getCurrentSession())
        val owner = checkNotNull(session.userId)
        require(attempt.owner == owner && chatId == attempt.chatId && text.trim().length in 1..10000)
        val request = attempt.request {
            preparePayload(session, chatId, text.trim(), replyToId, null, null, null, true) {}
        }
        check(session === wsClient.getCurrentSession())
        wsClient.request("schedule_chat_message", request).getOrThrow()
        check(session === wsClient.getCurrentSession())
    }

    suspend fun scheduled(chatId: Long): Result<List<ScheduledItem>> = onWorker {
        val session = checkNotNull(wsClient.getCurrentSession())
        val result = wsClient.request("list_scheduled_messages", buildJsonObject { put("chat_id", chatId) }).getOrThrow()
        check(session === wsClient.getCurrentSession())
        result.jsonObject.getValue("jobs").jsonArray.mapNotNull { item ->
            ScheduledItem.parse(item.jsonObject, chatId, checkNotNull(session.userId))
        }
    }

    suspend fun changeSchedule(item: ScheduledItem, at: Instant?): Result<Unit> = onWorker {
        check(item.owner == wsClient.accountId)
        wsClient.request(if (at == null) "cancel_scheduled_message" else "update_scheduled_message",
            buildJsonObject {
                put("id", item.id)
                if (at != null) put("due_at", at.toString())
            }).getOrThrow()
        check(item.owner == wsClient.accountId)
    }

    suspend fun sendTextMessage(
        chatId: Long,
        text: String,
        replyToId: Long? = null,
        pending: PendingMessage? = null,
        editing: MessageEntity? = null,
        persistPacket: suspend (String) -> Unit = {},
    ): Result<MessageEntity> = onWorker {
        val trimmed = text.trim()
        val file = pending?.attachment?.let(ChatAttachment::decode)
        require(trimmed.isNotEmpty() || file?.uploadId != null || pending?.sticker != null) { "Сообщение не может быть пустым" }

        val session = wsClient.getCurrentSession() ?: error("Сессия не найдена")
        val ownUserId = session.userId ?: error("ID пользователя не определён")

        val payload = preparePayload(session, chatId, trimmed, replyToId, file, pending, editing, false, persistPacket)
        val action = when {
            editing != null -> "edit_message"
            payload.containsKey("sticker_id") -> "send_sticker"
            else -> "send_message"
        }
        val el = wsClient.request(action, payload).getOrThrow()
        val dto = json.decodeFromJsonElement<WsMessageDto>(el)
        check(editing == null || editing.id == dto.id)
        check(dto.chatId == chatId && dto.senderId == ownUserId && session === wsClient.getCurrentSession())
        val entity = withContext(Dispatchers.Default) {
            dto.toEntity(session)
        }.let {
            if (dto.e2eeContent == null && it.isE2ee && it.senderId == ownUserId && it.chatId == chatId) {
                it.copy(text = legacyDisplayText(trimmed), e2eeDecrypted = true,
                    msgType = if (pending?.sticker != null) "sticker" else it.msgType,
                    attachment = pending?.sticker ?: file?.copy(uploadId = null)?.encode())
            } else it
        }
        recordMessage(session, entity)
        scheduleInboxRefresh()
        entity
    }

    suspend fun deleteMessage(chatId: Long, messageId: Long): Result<Unit> = runCatching {
        wsClient.request("delete_message", messageAction(chatId, messageId)).getOrThrow()
        recordDelete(chatId, messageId)
        scheduleInboxRefresh()
    }

    suspend fun react(chatId: Long, messageId: Long, emoji: String): Result<Unit> = runCatching {
        val result = wsClient.request("react", messageAction(chatId, messageId, emoji)).getOrThrow()
        applyReaction(chatId, messageId, checkNotNull(ReactionUpdate.parse(result.jsonObject)))
    }

    private suspend fun recordDelete(chatId: Long, messageId: Long) = database.withTransaction {
        historySync.changed(chatId, messageId)
        messageDao.markDeleted(messageId)
    }

    private suspend fun recordMessage(session: StoredSession?, message: MessageEntity) = database.withTransaction {
        check(session != null && session === wsClient.getCurrentSession())
        if (message.chatId in removedChats.value) return@withTransaction
        val old = messageDao.range(message.chatId, message.id, message.id).firstOrNull()
        if (acceptHistory(old, message)) {
            historySync.changed(message.chatId, message.id)
            messageDao.upsert(message)
        }
    }

    private suspend fun applyReaction(chatId: Long, messageId: Long, update: ReactionUpdate) {
        database.withTransaction {
            val current = messageDao.reactions(chatId, messageId) ?: return@withTransaction
            val counts = update.applyTo(parseReactions(current))
            historySync.changed(chatId, messageId)
            messageDao.updateReactions(messageId, json.encodeToString(counts))
        }
    }

    suspend fun setChatState(
        chatId: Long,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        muted: Boolean? = null,
    ) = setChatStates(listOf(chatId), pinned, archived, muted)

    suspend fun setChatStates(
        ids: List<Long>, pinned: Boolean? = null, archived: Boolean? = null, muted: Boolean? = null,
        unread: Boolean? = null,
    ): Result<Unit> = onWorker {
        require(ids.size in 1..100 && ids.distinct().size == ids.size)
        wsClient.request(
            "set_chat_state",
            buildJsonObject {
                putJsonArray("chat_ids") { ids.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                if (unread != null) put("unread", unread)
                if (pinned != null) put("pinned", pinned)
                if (archived != null) put("archived", archived)
                if (muted != null) put("muted", muted)
            },
        ).getOrThrow()
        refreshChats().getOrThrow()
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
                legacyDisplayText((obj["content"] ?: obj["text"] ?: obj["snippet"])?.jsonPrimitive?.contentOrNull.orEmpty()),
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

    suspend fun cancelAccountDeletion(): Result<WsUserSummaryDto> = onWorker {
        val owner = checkNotNull(wsClient.getCurrentSession())
        wsClient.request("cancel_account_deletion").getOrThrow()
        check(wsClient.getCurrentSession() === owner)
        getMe().getOrThrow().also { check(it.id == owner.userId && !it.pendingDeletion) }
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
        try {
            wsClient.logout()
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) { clearLocalChats() }
        }
    }

    private suspend fun clearLocalChats() {
        vault.clearOutbox()
        vault.clearDrafts()
        typingExpiry.values.forEach { it.cancel() }
        typingExpiry.clear()
        _typingByChat.value = emptyMap()
        removedChats.value = emptySet()
        database.withTransaction {
            chatDao.clearAll()
            messageDao.clearAll()
            messageDao.clearBoundaries()
            peerDao.clearAll()
        }
    }

    private suspend fun handlePushEvent(event: WsPushEvent) {
        val session = wsClient.getCurrentSession() ?: return
        when (event) {
            is WsPushEvent.NewMessage -> {
                val message = event.message.toEntity(session)
                if (session !== wsClient.getCurrentSession()) return
                recordMessage(session, message)
                scheduleInboxRefresh()
            }
            is WsPushEvent.MessageEdited -> {
                val message = event.message.toEntity(session)
                if (session !== wsClient.getCurrentSession()) return
                recordMessage(session, message)
                scheduleInboxRefresh()
            }
            is WsPushEvent.MessageDeleted -> {
                recordDelete(event.chatId, event.messageId)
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

    private fun WsMessageDto.deadlineMs(): Long? = expiresAt?.let {
        runCatching { Instant.parse(it).toEpochMilli() }.getOrDefault(0L)
    }

    private suspend fun WsChatDto.toEntity(session: StoredSession?): ChatEntity {
        val last = lastMessage
        val expiry = last?.deadlineMs()
        val preview = when {
            last == null || expiry.isDue() -> ""
            last.isDeleted -> "Сообщение удалено"
            last.isE2ee -> decryptE2eeBody(last, session)?.let { body ->
                body.text.ifBlank { body.attachment?.let { if (it.mediaKind == "voice") "Голосовое сообщение" else "Вложение" }
                    ?: if (body.sticker != null) "Стикер" else "Сообщение" }
            } ?: "Зашифрованное сообщение"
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
            lastMessagePreview = legacyDisplayText(preview),
            previewExpiresAtMs = expiry,
            lastMessageTime = last?.sentAt,
            lastMessageTimestamp = ts,
            unreadCount = unreadCount,
            markedUnread = markedUnread,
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
        val expiry = deadlineMs()
        val hidden = isDeleted || expiry.isDue()
        val decrypted = if (isE2ee && !hidden) decryptE2eeBody(this, session, signers) else null
        val stickerBody = when {
            hidden -> null
            isE2ee -> decrypted?.sticker
            msgType == "sticker" -> sticker as? JsonObject
            else -> null
        }
        val stickerMessage = stickerBody != null || (!isE2ee && msgType == "sticker")
        val file = when {
            hidden || stickerMessage || mediaUrl == null -> null
            isE2ee -> decrypted?.attachment?.let {
                ChatAttachment(ChatAttachment.cleanName(it.name), it.mimeType, it.size, it.mediaKind, it.fileKey)
            }
            else -> ChatAttachment(ChatAttachment.cleanName(mediaName), kind = msgType)
        }
        val text = when {
            hidden -> "Сообщение удалено"
            stickerMessage -> ""
            isE2ee -> decrypted?.text ?: "Зашифровано ключом другой сессии"
            else -> content.orEmpty()
        }
        val display = legacyDisplayText(text)
        return MessageEntity(
            id = id,
            chatId = chatId,
            senderId = senderId,
            senderDisplayName = senderDisplayName.ifBlank { senderUsername },
            msgType = if (stickerMessage) "sticker" else file?.kind ?: if (display != text) "legacy" else msgType,
            text = display,
            isE2ee = isE2ee,
            e2eeDecrypted = decrypted != null,
            replyToId = replyToId,
            mediaUrl = mediaUrl.takeIf { file != null },
            attachment = file?.encode() ?: stickerBody?.let { ChatSticker.parse(it)?.encode()?.toString() },
            reactionsJson = json.encodeToString(reactions),
            isDeleted = hidden,
            expiresAtMs = expiry,
            sentAt = sentAt,
            editedAt = editedAt,
        )
    }

    private suspend fun decryptE2eeBody(
        dto: WsMessageDto,
        session: StoredSession?,
        signers: MutableMap<Pair<Long, String>, String?> = mutableMapOf(),
    ): OrdinaryBody? {
        val raw = dto.e2eeContent ?: return null
        val ownUserId = session?.userId ?: return null
        return runCatching {
            val message = OrdinaryMessage(
                raw, dto.chatId, dto.senderId, dto.replyToId, dto.editedAt?.let { dto.id },
            )
            val identity = requireNotNull(session.decryptionKey(message.recipientEpoch(ownUserId)))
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
            message.openBody(ownUserId, identity, signer)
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
