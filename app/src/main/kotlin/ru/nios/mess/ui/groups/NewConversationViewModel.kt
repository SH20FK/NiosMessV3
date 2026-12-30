package ru.nios.mess.ui.groups

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsChatDto
import ru.nios.mess.core.network.WsConnectionState
import javax.inject.Inject

internal enum class Step(val title: String) {
    Menu("Новый чат"), Members("Участники группы"), Group("Новая группа"),
    Channel("Новый канал"), Invite("Вступить по ссылке"), Result("Чат готов"),
}

@HiltViewModel
internal class NewConversationViewModel @Inject constructor(
    private val ws: NiosWsClient,
    private val repository: MessengerRepository,
) : ViewModel() {
    val connection = ws.connectionState
    val account get() = ws.accountId
    private var current: ConversationDraft? = null

    // Keep an in-flight creation through rotation, without writing invite tokens to saved state.
    fun open(key: String, owner: Long, invite: String?): ConversationDraft {
        current?.let {
            if (it.key == key && it.owner == owner && (invite == null || it.initialInvite == invite)) return it
            it.cancel()
        }
        return ConversationDraft(key, owner, invite, ws, repository, viewModelScope).also { current = it }
    }

    fun release(draft: ConversationDraft) {
        draft.cancel()
        if (current === draft) current = null
    }
}

internal class ConversationDraft(
    val key: String,
    val owner: Long,
    val initialInvite: String?,
    private val ws: NiosWsClient,
    private val repository: MessengerRepository,
    private val scope: CoroutineScope,
) {
    var step by mutableStateOf(if (initialInvite == null) Step.Menu else Step.Invite)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var group by mutableStateOf(ConversationDetails())
    var channel by mutableStateOf(ConversationDetails())
    var query by mutableStateOf("")
    var people by mutableStateOf(emptyList<WsChatDto>())
        private set
    var searching by mutableStateOf(false)
        private set
    val selected = mutableStateMapOf<Long, WsChatDto>()
    var link by mutableStateOf(initialInvite.orEmpty())
        private set
    var preview by mutableStateOf<InvitePreview?>(null)
        private set
    var failed by mutableStateOf(emptySet<Long>())
        private set
    var openId by mutableStateOf<Long?>(null)
        private set
    private var chatId: Long? = null
    private var operation: Job? = null
    private var closed = false
    private var checkedInitial = false
    val active get() = !closed && ws.accountId == owner

    fun cancel() {
        closed = true
        operation?.cancel()
    }

    fun go(target: Step) {
        if (busy || chatId != null) return
        error = null
        step = target
    }

    fun updateLink(text: String) {
        if (busy) return
        preview = null
        error = null
        link = text
    }

    fun checkInitial() {
        if (!checkedInitial && initialInvite != null) {
            checkedInitial = true
            if (step == Step.Invite && link == initialInvite) inspect()
        }
    }

    suspend fun search() {
        val term = query.trim().removePrefix("@")
        people = emptyList()
        error = null
        searching = term.length >= 2
        if (!searching) return
        try {
            delay(300)
            if (!active) return
            val result = repository.search(term).getOrThrow()
            currentCoroutineContext().ensureActive()
            if (active) people = result.users.filter { it.id > 0 && it.id != owner }.distinctBy { it.id }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (active) error = "Не удалось найти людей. Проверьте соединение и повторите поиск."
        } finally {
            if (currentCoroutineContext().isActive) searching = false
        }
    }

    private suspend fun call(action: String, payload: JsonObject): JsonObject {
        currentCoroutineContext().ensureActive()
        check(active && ws.connectionState.value == WsConnectionState.Connected)
        val result = ws.request(action, payload).getOrThrow().jsonObject
        check(active)
        result["error"]?.jsonPrimitive?.contentOrNull?.let { kotlin.error(it) }
        return result
    }

    private fun submit(block: suspend () -> Unit) {
        if (!active || busy || openId != null) return
        busy = true
        error = null
        operation = scope.launch {
            try {
                block()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (active) error = when {
                    chatId != null -> "Чат уже существует. Не удалось обновить список чатов."
                    e.message.orEmpty().contains("already taken", true) -> "Этот адрес занят. Выберите другой."
                    e.message.orEmpty().contains("лимит", true) -> "Достигнут лимит публичных чатов. Выберите закрытый доступ."
                    e.message.orEmpty().contains("spam", true) -> "Для вашего аккаунта это действие ограничено."
                    step == Step.Invite -> "Не удалось проверить приглашение. Проверьте ссылку и подключение к сети."
                    else -> "Не удалось подтвердить создание. Проверьте список чатов перед повтором."
                }
            } finally {
                busy = false
            }
        }
    }

    fun inspect() {
        val code = conversationCode(link)
        if (code == null) {
            error = "Введите код или ссылку с сайта ni-os.ru."
            return
        }
        submit { preview = call("get_invite_info", invitePayload(code)).preview(code) }
    }

    fun join() {
        val checked = preview ?: return
        if (chatId != null || checked.code != conversationCode(link)) return
        submit {
            val result = call("join_chat", invitePayload(checked.code))
            complete(result)
        }
    }

    fun create() {
        val isChannel = step == Step.Channel
        if (chatId != null || (!isChannel && step != Step.Group)) return
        val details = if (isChannel) channel else group
        val members = if (isChannel) emptySet() else selected.keys.toSet() - owner
        if (!details.valid(isChannel) || (!isChannel && members.isEmpty())) return
        submit {
            val result = call("create_group", details.payload(isChannel, members))
            failed = result.failedInvitations(members)
            complete(result)
        }
    }

    private suspend fun complete(result: JsonObject) {
        val id = requireNotNull(result["chat_id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 })
        chatId = id
        step = Step.Result
        if (failed.isEmpty()) sync(id) else repository.refreshChats()
    }

    private suspend fun sync(id: Long) {
        check(active && repository.hasAccess(id, owner) && active)
        openId = id
    }

    fun openChat() = submit { sync(checkNotNull(chatId)) }

    fun retryFailed() = submit {
        val id = checkNotNull(chatId)
        // A retry never re-runs create_group or re-invites a successful participant.
        withTimeoutOrNull(20_000) {
            for (user in failed) {
                if (!active || ws.connectionState.value != WsConnectionState.Connected) break
                try {
                    call("invite_user", buildJsonObject { put("chat_id", id); put("user_id", user) })
                    failed = failed - user
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                }
            }
        }
        if (failed.isEmpty()) sync(id)
        else error = "Остальные приглашения не доставлены. Возможно, участники ограничили их в настройках."
    }
}
