package ru.nios.mess.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class ReactionTest {
    @Test fun actionsAreScopedToChat() {
        assertEquals("""{"chat_id":3,"message_id":7}""", messageAction(3, 7).toString())
        assertEquals("""{"chat_id":3,"message_id":7,"emoji":"🔥"}""", messageAction(3, 7, "🔥").toString())
    }

    @Test fun countsTrackSnapshotsAndDeltas() {
        fun parse(json: String) = ReactionUpdate.parse(Json.parseToJsonElement(json).jsonObject)
        val add = requireNotNull(parse("""{"action":"added","emoji":"👍"}"""))
        val remove = requireNotNull(parse("""{"action":"removed","emoji":"👍"}"""))
        val old = requireNotNull(parse("""{"reactions":{"🔥":2,"👍":1}}"""))
        val counts = old.applyTo(emptyMap())
        assertEquals(mapOf("🔥" to 2, "👍" to 2), add.applyTo(counts))
        assertEquals(mapOf("🔥" to 2), remove.applyTo(remove.applyTo(counts)))
        assertNull(parse("""{"action":"unknown","emoji":"👍"}"""))
    }
}
