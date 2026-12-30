package ru.nios.mess.core.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class ScheduleTest {
    private val due = Instant.parse("2026-12-30T23:59:00Z")

    @Test fun ambiguousResultReusesIdAndExactEnvelope() = runBlocking {
        val attempt = ScheduleAttempt(1, 23, due)
        val packet = buildJsonObject { put("chat_id", 23); put("e2ee_content", "cipher") }
        val first = attempt.request { packet }
        val retry = attempt.request { error("must not reseal") }
        assertSame(first, retry)
        assertSame(packet, first["payload"])
        val next = ScheduleAttempt(1, 23, due).request { packet }
        assertNotEquals(first["id"], next["id"])
        assertEquals(due.toString(), first.getValue("due_at").jsonPrimitive.content)
    }

    @Test fun ignoresForeignOrMalformedJobsAndDoesNotShowCiphertext() {
        val record = buildJsonObject {
            put("id", UUID.randomUUID().toString())
            put("chat_id", 23)
            put("due_at", due.toString())
            put("state", "failed")
            put("payload", buildJsonObject { put("e2ee_content", "cipher") })
        }
        assertNull(ScheduledItem.parse(record, 42, 1))
        assertNull(ScheduledItem.parse(JsonObject(record - "id"), 23, 1))
        val item = requireNotNull(ScheduledItem.parse(record, 23, 1))
        assertTrue(item.failed)
        assertEquals("Зашифрованное сообщение", item.label)
    }

    @Test fun refusesToScheduleForAnotherChat() = runBlocking {
        val attempt = ScheduleAttempt(1, 23, due)
        assertTrue(runCatching { attempt.request { buildJsonObject { put("chat_id", 2) } } }.isFailure)
    }
}
