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
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.network.WsChatDto
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsSessionItemDto
import ru.nios.mess.core.network.WsUserSummaryDto
import javax.inject.Inject

enum class ChatFilter(val label: String) {
    ALL("Все"),
    DIRECT("Личные"),
    GROUPS("Группы"),
    ARCHIVE("Архив"),
}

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

    private val _searchResults = MutableStateFlow<List<WsChatDto>>(emptyList())
    val searchResults: StateFlow<List<WsChatDto>> = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _me = MutableStateFlow<WsUserSummaryDto?>(null)
    val me: StateFlow<WsUserSummaryDto?> = _me.asStateFlow()

    private val _sessions = MutableStateFlow<List<WsSessionItemDto>>(emptyList())
    val sessions: StateFlow<List<WsSessionItemDto>> = _sessions.asStateFlow()

    private val _deviceFingerprint = MutableStateFlow<String?>(null)
    val deviceFingerprint: StateFlow<String?> = _deviceFingerprint.asStateFlow()

    private val _chatSecurity = MutableStateFlow<ChatSecurityInfo?>(null)
    val chatSecurity: StateFlow<ChatSecurityInfo?> = _chatSecurity.asStateFlow()

    init {
        viewModelScope.launch {
            _currentUserId.value = repository.getCurrentUserId()
            _deviceFingerprint.value = repository.getDeviceKeyFingerprint()
        }
        viewModelScope.launch {
            repository.connectionState.collect { st ->
                if (st == WsConnectionState.Connected) {
                    _currentUserId.value = repository.getCurrentUserId()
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

    fun openChat(chatId: Long) {
        currentChat = chatId
        _chatSecurity.value = null
        viewModelScope.launch {
            repository.refreshHistory(chatId)
            repository.markRead(chatId)
            repository.getChatSecurity(chatId).onSuccess { if (currentChat == chatId) _chatSecurity.value = it }
        }
    }

    fun loadChatSecurity(chatId: Long) {
        viewModelScope.launch {
            repository.getChatSecurity(chatId).onSuccess { if (currentChat == chatId) _chatSecurity.value = it }
        }
    }

    fun sendMessage(chatId: Long, text: String, replyToId: Long?, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = repository.sendTextMessage(chatId, text, replyToId)
            result.onFailure { _error.value = "Сообщение не отправлено. Повторите попытку." }
            onComplete(result.isSuccess)
        }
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
            )
        }
    }

    fun toggleArchive(chat: ChatEntity) {
        viewModelScope.launch {
            val newArchived = !chat.isArchived
            repository.setChatState(
                chatId = chat.id,
                archived = newArchived,
                pinned = if (newArchived) false else null,
            )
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
        _searchResults.value = emptyList()
        val term = query.trim().removePrefix("@")
        _isSearching.value = term.length >= 2
        if (!_isSearching.value) return
        searchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(300)
            val result = repository.search(term)
            if (query != _searchQuery.value) return@launch
            result.onSuccess { _searchResults.value = it }
                .onFailure { _error.value = "Не удалось выполнить поиск" }
            _isSearching.value = false
        }
    }

    fun loadProfile() {
        viewModelScope.launch {
            repository.getMe().onSuccess { _me.value = it }
            repository.listSessions().onSuccess { _sessions.value = it }
            _deviceFingerprint.value = repository.getDeviceKeyFingerprint()
        }
    }

    fun kickSession(sessionId: Long) {
        viewModelScope.launch {
            repository.kickSession(sessionId).onSuccess {
                _sessions.update { list -> list.filterNot { it.id == sessionId } }
            }
        }
    }

    fun logout(onLoggedOut: () -> Unit) {
        viewModelScope.launch {
            repository.logout()
            onLoggedOut()
        }
    }

    fun clearError() {
        _error.value = null
    }
}
