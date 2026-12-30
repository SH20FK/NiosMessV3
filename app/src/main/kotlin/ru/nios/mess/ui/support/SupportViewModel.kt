package ru.nios.mess.ui.support

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import ru.nios.mess.core.network.NiosWsClient
import ru.nios.mess.core.network.WsConnectionState
import javax.inject.Inject

@HiltViewModel
internal class SupportViewModel @Inject constructor(private val ws: NiosWsClient) : ViewModel() {
    val owner get() = ws.accountId
    val connection get() = ws.connectionState

    private suspend fun <T> request(
        account: Long,
        action: String,
        payload: JsonObject = JsonObject(emptyMap()),
        parse: (JsonElement) -> T,
    ): Result<T> = withContext(Dispatchers.IO) {
        runCatching {
            ensureActive()
            check(account > 0 && owner == account && connection.value == WsConnectionState.Connected)
            val result = ws.request(action, payload).getOrThrow()
            ensureActive()
            check(owner == account)
            parse(result)
        }.also { ensureActive() }
    }

    suspend fun list(account: Long) = request(account, "list_support_tickets") { it.ticketList(account) }

    suspend fun details(account: Long, ticket: SupportTicket) = request(
        account, "get_support_ticket", buildJsonObject { put("ticket_id", ticket.id) },
    ) { it.ticketDetails(account, ticket) }

    suspend fun create(account: Long, subject: String, body: String, copyright: Boolean): Result<SupportTicket> {
        val payload = ticketPayload(subject, body, copyright)
        return request(account, "create_support_ticket", payload) { it.createdTicket(account, payload) }
    }

    suspend fun reply(account: Long, ticket: SupportTicket, body: String) = request(
        account, "reply_support_ticket", ticket.replyPayload(body),
    ) {
        // Reply support varies by server version. Only a returned ticket confirms the write.
        require(it.jsonObject["ticket"] is JsonObject)
        it.ticketDetails(account, ticket)
    }
}
