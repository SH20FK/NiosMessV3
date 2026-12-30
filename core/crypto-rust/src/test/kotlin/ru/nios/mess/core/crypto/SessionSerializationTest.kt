package ru.nios.mess.core.crypto

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionSerializationTest {
    @Test
    fun roundTripLoginAndDeviceRegistration() {
        val session = StoredSession(messengerToken = "fixture", userId = 42L, displayName = "Лена")
        val registered = session.copy(identity = StoredIdentityKeys(
            "epoch", "private", "public", "seed", "verify", "key", "backup", "signature", true,
        ))
        for (value in listOf(session, registered)) {
            val encoded = Json.encodeToString(value)
            assertEquals(value, Json.decodeFromString<StoredSession>(encoded))
        }
    }

    @Test
    fun identicalRepliesHaveDistinctIdsAndSurviveSerialization() {
        val messages = List(3) { PendingMessage(9, "Привет", 7) }
        val outbox = StoredOutbox(42, messages)
        val restored = Json.decodeFromString<StoredOutbox>(Json.encodeToString(outbox))
        assertEquals(outbox, restored)
        assertEquals(3, restored.messages.map { it.id }.distinct().size)
    }
}
