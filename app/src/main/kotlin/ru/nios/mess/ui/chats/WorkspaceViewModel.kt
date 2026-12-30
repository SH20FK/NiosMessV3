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
) : ViewModel() {

    val chats: StateFlow<List<ChatEntity>> = repository.observeChats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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
        }
        loadChatSecurity(chatId)
    }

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

    fun sendMessage(chatId: Long, text: String, replyToId: Long?) {
        if (text.isBlank()) return
        val message = PendingMessage(chatId, text.trim(), replyToId)
        _pending.update { listOf(message) + it }
        dispatch(message)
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
                val sent = persist() && withContext(Dispatchers.IO) {
                    repository.sendTextMessage(message.chatId, message.text, message.replyTo).isSuccess
                }
                _pending.update { items ->
                    if (sent) items - message
                    else items.map { if (it.id == message.id) it.copy(failed = true) else it }
                }
                if (sent) persist()
            }
        }
        sends.add(job)
        job.invokeOnCompletion { sends.remove(job) }
    }

    fun notifyTyping(chatId: Long) {
        viewModelScope.launch { repository.sendTyping(chatId) }
    }

    fun deleteMessage(messageId: Long) {
        viewModelScope.launch { repository.deleteMessage(messageId) }
    }

    fun react(messageId: Long, emoji: String) {
        viewModelScope.launch { repository.react(messageId, emoji) }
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
        val term = query.trim().removePrefix("@")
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

    fun editProfile(name: String, bio: String, complete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = repository.updateProfile(name, bio).onSuccess { _me.value = it }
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
                owner = null
            }
            _me.value = null
            _sessions.value = null
            onSearchQueryChange("")
            repository.logout()
            onLoggedOut()
        }
    }

    fun clearError() {
        _error.value = null
    }
}
