package ru.nios.mess.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import ru.nios.mess.core.crypto.OrdinaryDraft
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.network.NiosWsClient

/** Null text denotes an existing, unreadable revision. Never replace it with an empty draft. */
class RemoteDraft internal constructor(val chatId: Long, val revision: Long, val text: String?)

internal fun decodeDrafts(session: StoredSession, rows: JsonArray): Map<Long, RemoteDraft> {
    require(rows.size <= 500)
    val result = mutableMapOf<Long, RemoteDraft>()
    for (row in rows) {
        val item = row.jsonObject
        val id = item.getValue("chat_id").jsonPrimitive.long
        val revision = item.getValue("revision").jsonPrimitive.long
        require(id > 0 && revision > 0 && id !in result)
        val text = try {
            OrdinaryDraft.open(session, id, item.getValue("epoch").jsonPrimitive.content, item.getValue("packet").jsonPrimitive.content)
        } catch (_: Exception) { null }
        result[id] = RemoteDraft(id, revision, text)
    }
    return result
}

class DraftExchange(private val ws: NiosWsClient) {
    private suspend fun active(owner: Long): StoredSession {
        val session = checkNotNull(ws.getCurrentSession())
        check(owner > 0 && session.userId == owner && session.identity?.registeredOnServer == true)
        return session
    }

    suspend fun load(owner: Long) = withContext(Dispatchers.IO) {
        val session = active(owner)
        val data = ws.request("ordinary_e2ee", buildJsonObject { put("op", "draft_get") }).getOrThrow()
        val drafts = decodeDrafts(session, data.jsonObject.getValue("drafts").jsonArray)
        check(session === active(owner))
        drafts
    }

    suspend fun publish(owner: Long, id: Long, text: String, previous: RemoteDraft?) = withContext(Dispatchers.IO) {
        require(previous == null || (previous.chatId == id && previous.text != null))
        require(text.isNotBlank())
        val session = active(owner)
        val revision = previous?.revision ?: 0L
        val packet = OrdinaryDraft.seal(session, id, text)
        check(session === active(owner))
        val data = ws.request("ordinary_e2ee", buildJsonObject {
            put("op", "draft_put")
            put("chat_id", id)
            put("revision", revision)
            put("epoch", checkNotNull(session.identity).epoch)
            put("packet", packet)
        }).getOrThrow()
        check(session === active(owner))
        check(data.jsonObject.getValue("revision").jsonPrimitive.long == revision + 1)
        RemoteDraft(id, revision + 1, text)
    }
}
