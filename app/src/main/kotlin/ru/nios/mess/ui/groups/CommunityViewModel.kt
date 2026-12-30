package ru.nios.mess.ui.groups

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import ru.nios.mess.core.network.WsPushEvent
import javax.inject.Inject

@HiltViewModel
internal class CommunityViewModel @Inject constructor(
    private val ws: NiosWsClient,
    private val repository: MessengerRepository,
) : ViewModel() {
    val account get() = ws.accountId
    val connection = ws.connectionState
    private var current: CommunitySession? = null

    fun open(chat: Long, account: Long): CommunitySession {
        current?.let {
            if (it.id == chat && it.account == account) return it
            it.dispose()
        }
        return CommunitySession(chat, account, ws, repository, viewModelScope).also { current = it }
    }

    fun release(session: CommunitySession) {
        session.dispose()
        if (current === session) current = null
    }
}

internal class CommunitySession(
    val id: Long,
    val account: Long,
    private val ws: NiosWsClient,
    private val repository: MessengerRepository,
    private val scope: CoroutineScope,
) {
    var profile by mutableStateOf<CommunityProfile?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var left by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var disposed = false
    private var reloadPending = false
    private var job: Job? = null
    val active get() = !disposed && account > 0 && ws.accountId == account
    private val payload = buildJsonObject { put("chat_id", id) }

    fun dispose() {
        disposed = true
        if (!saving && !left) job?.cancel()
    }

    suspend fun observe() {
        ws.events.collect {
            if (it is WsPushEvent.ChatUpdated && (it.chatId == null || it.chatId == id)) refresh()
        }
    }

    private suspend fun request(action: String, data: JsonObject = payload): JsonElement {
        currentCoroutineContext().ensureActive()
        check(active && ws.connectionState.value == WsConnectionState.Connected)
        val result = ws.request(action, data).getOrThrow()
        check(account == ws.accountId)
        (result as? JsonObject)?.get("error")?.jsonPrimitive?.contentOrNull?.let { kotlin.error(it) }
        return result
    }

    fun refresh() {
        if (busy) reloadPending = true else execute()
    }

    fun leave() {
        if (profile?.topic == false) execute("leave_chat")
    }

    fun update(next: CommunitySettings) {
        val details = profile ?: return
        if (details.manager && next.valid && details.settings != next) execute("update_chat", details.update(next))
    }

    fun invite(username: String) {
        if (profile?.manager == true && username.isNotBlank()) execute("invite_user", buildJsonObject {
            put("chat_id", id)
            put("username", username.trim().removePrefix("@"))
        })
    }

    fun moderate(member: CommunityMember, action: MemberAction, reason: String) {
        val details = profile ?: return
        if (member in details.members && action in details.actions(member)) {
            execute(action.method, details.moderation(member, action, reason))
        }
    }

    private fun execute(action: String? = null, data: JsonObject = payload) {
        if (!active || busy || left || ws.connectionState.value != WsConnectionState.Connected) return
        busy = true
        saving = action != null
        error = null
        job = scope.launch {
            var applied = false
            try {
                if (action != null) {
                    val response = request(action, data).jsonObject
                    val confirmation = response["message"]?.jsonPrimitive?.contentOrNull
                    check(!confirmation.isNullOrBlank())
                    if (action == "leave_chat") check(confirmation.equals("Left chat", ignoreCase = true))
                    applied = true
                    revision++
                    if (action == "leave_chat") left = true
                    // Finish the local inbox reconciliation even if navigation closes the sheet.
                    repository.refreshChats()
                    if (left || !active) return@launch
                }
                val info = request("get_chat").jsonObject
                val summary = info.community(id, account, JsonArray(emptyList()))
                try {
                    val rows = request("get_members").jsonArray
                    val result = withContext(Dispatchers.Default) { info.community(id, account, rows) }
                    if (active) profile = result
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (e.deniesMembership()) throw e
                    if (active) {
                        profile = summary
                        error = "Не удалось получить список участников. Управление временно недоступно."
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (!active) return@launch
                val message = e.message.orEmpty()
                // A moderation error may refer to the target, not to the current account.
                if ((action == null || applied || action == "leave_chat") && e.deniesMembership()) {
                    profile = null
                    left = true
                    repository.refreshChats()
                } else {
                    if (action == null || applied || message.contains("admin access", true)) profile = null
                    error = when {
                        applied -> "Изменения сохранены. Обновите сведения о чате."
                        action == null -> "Не удалось загрузить сведения о чате."
                        action == "invite_user" -> "Проверьте адрес. Возможно, человек уже состоит в чате или ограничил приглашения."
                        action == "leave_chat" -> "Не удалось подтвердить выход. Обновите сведения о чате."
                        else -> "Не удалось сохранить изменения. Проверьте подключение и ваши права."
                    }
                }
            } finally {
                busy = false
                saving = false
                if (reloadPending) {
                    reloadPending = false
                    refresh()
                }
            }
        }
    }
}

private fun Exception.deniesMembership() = message.orEmpty().let {
    it.contains("not a member", true) || it.contains("not in this chat", true)
}
