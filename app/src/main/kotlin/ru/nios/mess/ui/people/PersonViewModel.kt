package ru.nios.mess.ui.people

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.ui.profile.confirmsBlock
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

@HiltViewModel
internal class PersonViewModel @Inject constructor(
    private val ws: NiosWsClient,
    private val repository: MessengerRepository,
) : ViewModel() {
    val owner get() = ws.accountId
    val connection get() = ws.connectionState

    private suspend fun requireOwner(account: Long) {
        coroutineContext.ensureActive()
        check(account > 0 && owner == account)
    }

    private suspend fun <T> forOwner(account: Long, operation: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                requireOwner(account)
                operation().also { requireOwner(account) }
            }
        }

    suspend fun load(account: Long, username: String, expectedId: Long?) = forOwner(account) {
        val query = buildJsonObject {
            if (expectedId != null) put("user_id", expectedId)
            else put("username", username.trim().removePrefix("@").also { require(it.isNotBlank()) })
        }
        ws.request("get_profile", query).getOrThrow().jsonObject.toPerson(expectedId)
    }

    suspend fun changeBlock(account: Long, person: Person) = forOwner(account) {
        val user = person.identity
        require(user.canBlock(account))
        val block = !person.blockedByMe
        val action = if (block) "block_user" else "unblock_user"
        val result = ws.request(action, buildJsonObject { put("user_id", user.id) }).getOrThrow()
        check(result.jsonObject.confirmsBlock(user.id, block))
        viewModelScope.launch { if (owner == account) repository.refreshChats() }
        person.withBlock(block)
    }

    fun reportChat(account: Long, userId: Long): Flow<Long?> = repository.observeChats()
        .map { chats ->
            requireOwner(account)
            chats.firstOrNull { it.isReportChat(userId) }?.id
        }.distinctUntilChanged().catch { emit(null) }

    suspend fun report(account: Long, person: Person, chatId: Long, reason: ReportReason) = forOwner(account) {
        val chat = checkNotNull(repository.observeChat(chatId).first())
        val request = person.reportRequest(account, chat, reason)
        requireOwner(account)
        val result = ws.request("report", request).getOrThrow().jsonObject
        check(result["status"]?.jsonPrimitive?.contentOrNull == "success")
    }
}
