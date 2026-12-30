package ru.nios.mess.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.PrivacyRuleDto
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

@HiltViewModel
internal class PrivacyViewModel @Inject constructor(
    private val repository: MessengerRepository,
    private val ws: NiosWsClient,
) : ViewModel() {
    val owner get() = ws.accountId
    val connection get() = ws.connectionState
    private val lookups = Semaphore(3)

    private suspend fun <T> forOwner(expected: Long, action: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                coroutineContext.ensureActive()
                check(expected > 0 && owner == expected)
                action().also {
                    coroutineContext.ensureActive()
                    check(owner == expected)
                }
            }
        }

    suspend fun load(account: Long) = forOwner(account) { repository.getPrivacy().getOrThrow() }

    suspend fun save(account: Long, original: PrivacyRuleDto, revision: Long, edited: PrivacyRuleDto) =
        forOwner(account) {
            require(edited.key == original.key && edited.validExceptions(account))
            val current = repository.getPrivacy().getOrThrow()
            check(current.matchesOriginal(original, revision)) { "RevisionConflict" }
            val payload = edited.changeRequest(current.revision)
            coroutineContext.ensureActive()
            check(owner == account)
            val reply = ws.request("set_privacy", payload).getOrThrow().jsonObject
            check(reply["key"]?.jsonPrimitive?.contentOrNull == edited.key) {
                reply["error"]?.jsonPrimitive?.contentOrNull ?: "Правило не подтверждено"
            }
        }

    suspend fun search(account: Long, query: String) = forOwner(account) {
        repository.search(query).getOrThrow().users
            .filter { it.id > 0 && it.id != account }.distinctBy { it.id }
            .map { PrivacyPerson(it.id, it.username.orEmpty().trim().removePrefix("@"), it.name, it.avatarUrl) }
    }

    suspend fun lookup(account: Long, id: Long) = lookups.withPermit {
        forOwner(account) {
            val reply = ws.request("get_profile", buildJsonObject { put("user_id", id) }).getOrThrow()
            reply.jsonObject.privacyPerson().also { check(it.id == id) }
        }
    }

    suspend fun blocked(account: Long) = forOwner(account) {
        ws.request("list_blocked").getOrThrow().jsonObject.blockedPeople(account)
    }

    suspend fun changeBlock(account: Long, person: PrivacyPerson, blocked: Boolean) = forOwner(account) {
        require(person.id > 0 && person.id != account && (!blocked || person.canBlock(account)))
        val action = if (blocked) "block_user" else "unblock_user"
        val reply = ws.request(action, buildJsonObject { put("user_id", person.id) }).getOrThrow()
        check(reply.jsonObject.confirmsBlock(person.id, blocked))
        viewModelScope.launch { if (owner == account) repository.refreshChats() }
        Unit
    }
}
