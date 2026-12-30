package ru.nios.mess.core.data

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.crypto.OrdinaryBackup
import ru.nios.mess.core.crypto.OrdinaryDraft
import ru.nios.mess.core.crypto.StoredSession

class DraftExchangeTest {
    private val keys = OrdinaryBackup.create(42).copy(registeredOnServer = true)
    private val session = StoredSession(userId = 42, identity = keys)
    private fun draft(chat: Long, revision: Long = 1, packet: String = OrdinaryDraft.seal(session, chat, "text")) = buildJsonObject {
        put("chat_id", chat)
        put("revision", revision)
        put("epoch", keys.epoch)
        put("packet", packet)
    }

    @Test fun unreadableRevisionStaysSeparateFromAnEmptyDraft() {
        val rows = JsonArray(listOf(draft(7), draft(8, 2, "invalid"), draft(9, 3, OrdinaryDraft.seal(session, 9, ""))))
        val parsed = decodeDrafts(session, rows)
        assertEquals("text", parsed.getValue(7).text)
        assertEquals(2L, parsed.getValue(8).revision)
        assertNull(parsed.getValue(8).text)
        assertEquals("", parsed.getValue(9).text)
    }

    @Test fun invalidSnapshotIsNeverTreatedAsAnEmptyAccount() {
        val row = draft(1)
        listOf(listOf(row, row), listOf(draft(3, 0)), List(501) { row }).forEach {
            assertTrue(runCatching { decodeDrafts(session, JsonArray(it)) }.isFailure)
        }
    }
}
