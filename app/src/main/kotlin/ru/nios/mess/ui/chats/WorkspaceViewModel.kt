package ru.nios.mess.ui.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.ChatSecurityInfo
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.data.SearchResults
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nios.mess.core.crypto.PendingMessage
import ru.nios.mess.core.crypto.ChatDraft
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsSessionItemDto
import ru.nios.mess.core.network.WsUserSummaryDto
import javax.inject.Inject

enum class ChatFilter(val label: String) {
    ALL("Все"),
    UNREAD("Непрочитанные"),
    DIRECT("Личные"),
    GROUPS("Группы"),
    ARCHIVE("Архив"),
}

enum class HistoryState { LOADING, READY, FAILED }

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val repository: MessengerRepository,
    val push: ru.nios.mess.notifications.PushController,
    val keyTransfer: ru.nios.mess.core.data.KeyTransferRepository,
) : ViewModel() {

    val chats: StateFlow<List<ChatEntity>> = repository.observeChats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val accessLost = repository.accessLost
    val connectionState: StateFlow<WsConnectionState> = repository.connectionState

    val typingByChat: StateFlow<Map<Long, Set<Long>>> = repository.typingByChat

    private val _selectedFilter = MutableStateFlow(ChatFilter.ALL)
    val selectedFilter: StateFlow<ChatFilter> = _selectedFilter.asStateFlow()

    private val _currentUserId = MutableStateFlow<Long?>(null)
    val currentUserId: StateFlow<Long?> = _currentUserId.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow(SearchResults())
    val searchResults = _searchResults.asStateFlow()
    val searchFailed = MutableStateFlow(false)
    val profileFailed = MutableStateFlow(false)
    val sessionsFailed = MutableStateFlow(false)
    val history = MutableStateFlow(HistoryState.LOADING)
    private val _pending = MutableStateFlow<List<PendingMessage>>(emptyList())
    val pending = _pending.asStateFlow()
    private val storage = Mutex()
    private val _drafts = MutableStateFlow<Map<Long, ChatDraft>>(emptyMap())
    val drafts = _drafts.asStateFlow()

    internal val draftExchange get() = repository.draftExchange

    internal suspend fun importDrafts(
        account: Long,
        expected: Map<Long, ChatDraft>,
        imported: Map<Long, String>,
    ) = storage.withLock {
        check(imported.isNotEmpty() && owner == account)
        val allowed = chats.value.filterNot { it.isSecret }.mapTo(hashSetOf()) { it.id }
        val before = _drafts.value
        check(imported.all { (id, text) -> id in allowed && before[id] == expected[id] && text.isNotBlank() })
        val next = before + imported.mapValues { ChatDraft(it.value) }
        repository.saveDrafts(account, next)
        check(owner == account)
        _drafts.update { latest ->
            latest + next.filterKeys { it in imported && latest[it] == before[it] }
        }
        check(imported.keys.all { _drafts.value[it] == next[it] })
    }

    fun saveDraft(chatId: Long, value: ChatDraft) {
        val account = owner ?: return
        val draft = value.takeUnless { it.text.isBlank() && it.replyId == null }
        if (_drafts.value[chatId] == draft) return
        _drafts.update { if (draft == null) it - chatId else it + (chatId to draft) }
        viewModelScope.launch {
            storage.withLock {
                if (owner == account) {
                    try {
                        repository.saveDrafts(account, _drafts.value)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { _error.value = "Не удалось сохранить черновик" }
                }
            }
        }
    }
    private var owner: Long? = null

    private suspend fun bindAccount() = storage.withLock {
        val id = repository.getCurrentUserId() ?: return@withLock
        if (id != owner) {
            _pending.value = try {
                repository.loadOutbox(id)
            } catch (_: java.io.IOException) {
                _error.value = "Не удалось загрузить очередь отправки"
                emptyList()
            }
            _drafts.value = try { repository.loadDrafts(id) } catch (_: java.io.IOException) {
                _error.value = "Не удалось загрузить черновики"
                emptyMap()
            }
            owner = id
        }
        _currentUserId.value = id
    }

    private suspend fun persist(): Boolean = storage.withLock {
        val id = owner ?: return@withLock false
        try {
            repository.saveOutbox(id, pending.value)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            _error.value = "Не удалось сохранить очередь на устройстве"
            false
        }
    }

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _me = MutableStateFlow<WsUserSummaryDto?>(null)
    val me: StateFlow<WsUserSummaryDto?> = _me.asStateFlow()

    private val _sessions = MutableStateFlow<List<WsSessionItemDto>?>(null)
    val sessions: StateFlow<List<WsSessionItemDto>?> = _sessions.asStateFlow()

    private val _deviceFingerprint = MutableStateFlow<String?>(null)
    val deviceFingerprint: StateFlow<String?> = _deviceFingerprint.asStateFlow()

    private val _chatSecurity = MutableStateFlow<ChatSecurityInfo?>(null)
    val chatSecurity: StateFlow<ChatSecurityInfo?> = _chatSecurity.asStateFlow()

    init {
        viewModelScope.launch {
            bindAccount()
            _deviceFingerprint.value = repository.getDeviceKeyFingerprint()
        }
        viewModelScope.launch {
            repository.connectionState.collect { st ->
                if (st == WsConnectionState.Connected) {
                    bindAccount()
                    loadProfile()
                    _deviceFingerprint.value = repository.getDeviceKeyFingerprint()
                }
            }
        }
    }

    fun selectFilter(filter: ChatFilter) {
        _selectedFilter.value = filter
    }

    fun refreshChats() {
        viewModelScope.launch {
            _isRefreshing.value = true
            repository.refreshChats()
                .onSuccess { _error.value = null }
                .onFailure { _error.value = it.message }
            _isRefreshing.value = false
        }
    }

    suspend fun canOpenChat(chatId: Long, expected: Long): Boolean =
        expected == owner && repository.hasAccess(chatId, expected) && expected == owner

    fun observeChat(chatId: Long) = repository.observeChat(chatId)
    fun observeMessages(chatId: Long) = repository.observeMessages(chatId)
    fun parseReactions(jsonStr: String) = repository.parseReactions(jsonStr)

    private var currentChat: Long? = null

    private var historyJob: Job? = null

    fun openChat(chatId: Long) {
        currentChat = chatId
        historyJob?.cancel()
        history.value = HistoryState.LOADING
        _chatSecurity.value = null
        historyJob = viewModelScope.launch {
            val result = repository.refreshHistory(chatId)
            if (isActive) history.value = if (result.isSuccess) HistoryState.READY else HistoryState.FAILED
            result.getOrNull()?.let { repository.recoverHistory(chatId, it) }
        }
        loadChatSecurity(chatId)
    }

    suspend fun loadEarlier(chatId: Long, before: Long) =
        repository.refreshHistory(chatId, before = before)

    suspend fun findMessage(chatId: Long, id: Long): Boolean {
        // Keep the entire stretch of conversation navigable when jumping to an older result.
        var before: Long? = null
        while (true) {
            val oldest = repository.refreshHistory(chatId, pageSize = 100, before = before)
                .getOrNull() ?: return false
            if (oldest <= id) return true
            if (before != null && oldest >= before) return false
            before = oldest
        }
    }

    fun read(chatId: Long) {
        viewModelScope.launch { repository.markRead(chatId) }
    }

    fun loadChatSecurity(chatId: Long) {
        viewModelScope.launch {
            repository.getChatSecurity(chatId).onSuccess { if (currentChat == chatId) _chatSecurity.value = it }
        }
    }

    private val queues = mutableMapOf<Long, Mutex>()
    private val sends = mutableSetOf<Job>()

    fun sendMessage(chatId: Long, text: String, replyToId: Long?, queued: (Boolean) -> Unit = {}) {
        val account = owner
        if (account == null || text.isBlank()) return queued(false)
        val message = PendingMessage(chatId, text.trim(), replyToId)
        enqueue(message, account, consumeDraft = true, queued = queued)
    }

    suspend fun loadStickers() = repository.savedStickers(checkNotNull(owner))

    suspend fun sendSticker(chatId: Long, reply: Long?, sticker: ru.nios.mess.core.data.ChatSticker): Boolean {
        val account = owner ?: return false
        if (chats.value.none { it.id == chatId && !it.isSecret }) return false
        val queued = kotlinx.coroutines.CompletableDeferred<Boolean>()
        enqueue(PendingMessage(chatId, "", reply, sticker = sticker.encode().toString()), account) { queued.complete(it) }
        return queued.await()
    }

    suspend fun upload(chatId: Long, reply: Long?, bytes: ByteArray, name: String, mime: String?, kind: String,
                       caption: String, progress: (Float) -> Unit): Boolean {
        val account = owner ?: return false
        val file = repository.prepareFile(chatId, bytes, name, mime, kind, progress).getOrElse { return false }
        if (owner != account) return false
        val sent = kotlinx.coroutines.CompletableDeferred<Boolean>()
        enqueue(PendingMessage(chatId, caption, reply, attachment = file), account) { sent.complete(it) }
        return sent.await()
    }

    suspend fun edit(message: ru.nios.mess.core.data.MessageEntity, text: String): Boolean =
        repository.sendTextMessage(message.chatId, text, message.replyToId, editing = message).isSuccess

    suspend fun forward(message: ru.nios.mess.core.data.MessageEntity, destination: Long?): Boolean {
        val account = owner ?: return false
        if (message.isDeleted || message.mediaUrl != null || message.msgType != "text" || message.text.isBlank() ||
            message.isE2ee && !message.e2eeDecrypted || chats.value.none { it.id == message.chatId && !it.isSecret }) return false
        val target = destination ?: chats.value.firstOrNull { it.isSaved }?.id
            ?: repository.openSavedMessages().getOrNull() ?: return false
        if (account != owner || destination != null && chats.value.none { it.id == target && !it.isSecret }) return false
        val queued = kotlinx.coroutines.CompletableDeferred<Boolean>()
        enqueue(PendingMessage(target, message.text, null), account) { queued.complete(it) }
        return queued.await()
    }

    suspend fun download(message: ru.nios.mess.core.data.MessageEntity, progress: (Float) -> Unit) =
        repository.downloadFile(message, progress)

    private fun enqueue(message: PendingMessage, account: Long, consumeDraft: Boolean = false, queued: (Boolean) -> Unit) {
        val job = viewModelScope.launch {
            val stored = storage.withLock {
                if (owner != account) return@withLock false
                try {
                    val draft = _drafts.value[message.chatId]
                    val matches = consumeDraft && draft != null && draft.replyId == message.replyTo &&
                        withExcerpt(draft.text.trim(), draft.excerpt) == message.text
                    val remaining = if (matches) _drafts.value - message.chatId else null
                    repository.saveOutbox(account, listOf(message) + pending.value, remaining)
                    if (matches && _drafts.value[message.chatId] == draft) {
                        _drafts.update { it - message.chatId }
                    }
                    _pending.update { listOf(message) + it }
                    true
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) {
                    _error.value = "Не удалось записать сообщение. Текст остался в поле ввода."
                    false
                }
            }
            queued(stored)
            if (stored) dispatch(message)
        }
        track(job)
    }

    private fun track(job: Job) {
        sends.add(job)
        job.invokeOnCompletion { sends.remove(job) }
    }

    fun retry(message: PendingMessage) {
        if (!message.failed || message !in pending.value) return
        val retry = message.copy(failed = false)
        _pending.update { items -> items.map { if (it.id == message.id) retry else it } }
        dispatch(retry)
    }

    fun discard(message: PendingMessage) {
        if (message.failed) {
            _pending.update { it - message }
            viewModelScope.launch { persist() }
        }
    }

    private fun dispatch(message: PendingMessage) {
        val lock = queues.getOrPut(message.chatId) { Mutex() }
        val job = viewModelScope.launch {
            lock.withLock {
                if (message.sealedPacket != null && !persist()) {
                    _pending.update { list -> list.map { if (it.id == message.id) it.copy(failed = true) else it } }
                    return@withLock
                }
                val result = repository.sendTextMessage(message.chatId, message.text, message.replyTo, message) { packet ->
                    // Persist the signed envelope before the first byte can reach the server.
                    // An explicit retry reuses it even if the previous response was lost.
                    withContext(Dispatchers.Main.immediate) {
                        _pending.update { list ->
                            list.map { if (it.id == message.id) it.copy(sealedPacket = packet) else it }
                        }
                        check(persist()) { "Не удалось сохранить сообщение" }
                    }
                }
                _pending.update { items ->
                    if (result.isSuccess) items.filterNot { it.id == message.id }
                    else items.map { if (it.id == message.id) it.copy(failed = true) else it }
                }
                if (result.isSuccess) persist()
                else _error.value = when (val reason = result.exceptionOrNull()?.message) {
                    "Ключи изменились. Проверьте историю перед повторной отправкой.",
                    "Восстановите ключи переписки в настройках." -> reason
                    else -> "Нет подтверждения отправки. Сообщение сохранено в очереди."
                }
            }
        }
        track(job)
    }

    fun notifyTyping(chatId: Long) {
        viewModelScope.launch { repository.sendTyping(chatId) }
    }

    fun deleteMessage(chatId: Long, messageId: Long) {
        viewModelScope.launch {
            repository.deleteMessage(chatId, messageId)
                .onFailure { _error.value = "Не удалось удалить сообщение" }
        }
    }

    fun react(chatId: Long, messageId: Long, emoji: String) {
        viewModelScope.launch {
            repository.react(chatId, messageId, emoji)
                .onFailure { _error.value = "Не удалось изменить реакцию" }
        }
    }

    fun bulk(chosen: List<ChatEntity>, action: ChatBulkAction, enabled: Boolean) {
        val ids = chosen.filterNot { it.isSaved }.map { it.id }.distinct()
        if (ids.size !in 1..100) {
            _error.value = "Выберите до 100 чатов"
            return
        }
        viewModelScope.launch {
            repository.setChatStates(ids,
                pinned = enabled.takeIf { action == ChatBulkAction.PIN },
                muted = enabled.takeIf { action == ChatBulkAction.MUTE },
                archived = enabled.takeIf { action == ChatBulkAction.ARCHIVE },
                unread = enabled.takeIf { action == ChatBulkAction.UNREAD },
            ).onFailure { _error.value = "Не удалось изменить выбранные чаты" }
        }
    }

    fun togglePin(chat: ChatEntity) {
        viewModelScope.launch {
            val newPinned = !chat.isPinned
            repository.setChatState(
                chatId = chat.id,
                pinned = newPinned,
                archived = if (newPinned) false else null,
            ).onFailure { _error.value = "Не удалось изменить закрепление" }
        }
    }

    fun toggleMute(chat: ChatEntity) {
        viewModelScope.launch {
            repository.setChatState(chat.id, muted = !chat.notificationsMuted)
                .onFailure { _error.value = "Не удалось изменить уведомления" }
        }
    }

    fun toggleArchive(chat: ChatEntity) {
        viewModelScope.launch {
            val newArchived = !chat.isArchived
            repository.setChatState(
                chatId = chat.id,
                archived = newArchived,
                pinned = if (newArchived) false else null,
            ).onFailure { _error.value = "Не удалось изменить архив" }
        }
    }

    fun openDirect(username: String, onOpened: (Long) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            repository.openDirect(username)
                .onSuccess(onOpened)
                .onFailure { onError(it.message ?: "Не удалось открыть диалог") }
        }
    }

    fun openSavedMessages(onOpened: (Long) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            repository.openSavedMessages()
                .onSuccess(onOpened)
                .onFailure { onError(it.message ?: "Не удалось открыть Избранное") }
        }
    }

    private var searchJob: kotlinx.coroutines.Job? = null

    fun onSearchQueryChange(query: String) {
        searchJob?.cancel()
        _searchQuery.value = query
        _searchResults.value = SearchResults()
        searchFailed.value = false
        val term = searchTerm(query)
        _isSearching.value = term.length >= 2
        if (!_isSearching.value) return
        searchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(300)
            val result = repository.search(term)
            if (!isActive || query != _searchQuery.value) return@launch
            result.onSuccess { _searchResults.value = it }
                .onFailure { searchFailed.value = true }
            _isSearching.value = false
        }
    }

    fun loadProfile() {
        viewModelScope.launch {
            profileFailed.value = false
            repository.getMe().onSuccess { _me.value = it }.onFailure { profileFailed.value = true }
        }
    }

    suspend fun cancelDeletion(): Boolean {
        val user = owner ?: return false
        if (_me.value?.pendingDeletion != true) return false
        val updated = repository.cancelAccountDeletion().getOrNull() ?: return false
        if (owner != user || updated.id != user) return false
        _me.value = updated
        return true
    }

    private fun mergeProfile(profile: WsUserSummaryDto) {
        _me.update { previous ->
            if (previous != null && previous.id == profile.id) previous.copy(
                username = profile.username.ifBlank { previous.username },
                displayName = profile.displayName.ifBlank { previous.displayName },
                bio = profile.bio, avatarUrl = profile.avatarUrl ?: previous.avatarUrl,
            ) else previous
        }
        loadProfile()
    }

    fun editProfile(name: String, bio: String, complete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = repository.updateProfile(name, bio).onSuccess(::mergeProfile)
            complete(result.isSuccess)
        }
    }

    fun renameUser(username: String, complete: (String?) -> Unit) {
        viewModelScope.launch {
            val result = repository.renameUser(username).onSuccess(::mergeProfile)
            complete(result.exceptionOrNull()?.let { error ->
                if (error.message?.contains("Username taken", ignoreCase = true) == true)
                    "Это имя уже занято" else "Не удалось изменить имя пользователя. Попробуйте ещё раз."
            })
        }
    }

    fun uploadAvatar(jpeg: ByteArray, complete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = repository.uploadAvatar(jpeg).onSuccess { url ->
                _me.update { it?.copy(avatarUrl = url) }
            }
            complete(result.isSuccess)
        }
    }

    fun loadSettings() {
        viewModelScope.launch {
            sessionsFailed.value = false
            repository.listSessions().onSuccess { _sessions.value = it }.onFailure { sessionsFailed.value = true }
            _deviceFingerprint.value = repository.getDeviceKeyFingerprint()
        }
    }

    fun kickSession(sessionId: Long) {
        viewModelScope.launch {
            repository.kickSession(sessionId).onSuccess {
                _sessions.update { list -> list?.filterNot { it.id == sessionId } }
            }.onFailure { _error.value = "Не удалось завершить сессию" }
        }
    }

    fun logout(onLoggedOut: () -> Unit) {
        viewModelScope.launch {
            sends.toList().forEach { it.cancel() }
            historyJob?.cancel()
            storage.withLock {
                _pending.value = emptyList()
                _drafts.value = emptyMap()
                owner = null
            }
            _me.value = null
            _sessions.value = null
            onSearchQueryChange("")
            kotlinx.coroutines.withTimeoutOrNull(2500L) { runCatching { push.logout() } }
            repository.logout()
            onLoggedOut()
        }
    }

    fun clearError() {
        _error.value = null
    }
}
