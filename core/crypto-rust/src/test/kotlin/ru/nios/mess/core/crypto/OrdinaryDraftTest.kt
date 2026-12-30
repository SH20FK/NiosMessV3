package ru.nios.mess.core.crypto

import org.junit.Assert.*
import org.junit.Test

class OrdinaryDraftTest {
    private val current = OrdinaryBackup.create(42).copy(registeredOnServer = true)
    private val session = StoredSession(userId = 42, identity = current)

    @Test fun readsIndependentV1Packet() {
        // Independent interoperability fixture with synthetic key and nonce.
        val keys = current.copy(epoch = "11111111-1111-4111-8111-111111111111", dhPrivateB64 = ByteArray(32) { 7 }.b64())
        val packet = "CQkJCQkJCQkJCQkJtQJoGrczUoV9WRpdv5rBlBoZ3lm590FoOmNdXNVMwckM"
        assertEquals("Привет 🎧", OrdinaryDraft.open(session.copy(identity = keys), 56, keys.epoch, packet))
    }

    @Test fun chatAndOwnerMustMatchAndRetiredKeyIsReadOnly() {
        val packet = OrdinaryDraft.seal(session, 5, " test ")
        val next = session.withIdentity(OrdinaryBackup.create(42).copy(registeredOnServer = true))
        assertEquals(" test ", OrdinaryDraft.open(next, 5, current.epoch, packet))
        assertTrue(runCatching { OrdinaryDraft.open(next, 6, current.epoch, packet) }.isFailure)
        assertTrue(runCatching { OrdinaryDraft.open(next.copy(userId = 22), 5, current.epoch, packet) }.isFailure)
        assertTrue(runCatching { OrdinaryDraft.seal(next.copy(identity = next.identity!!.previous.first()), 5, "a") }.isFailure)
    }

    @Test fun boundsAreInUtf8Bytes() {
        assertTrue(runCatching { OrdinaryDraft.seal(session, 5, "я".repeat(16001)) }.isFailure)
        val packet = OrdinaryDraft.seal(session, 5, "я".repeat(16000))
        assertEquals(16000, OrdinaryDraft.open(session, 5, current.epoch, packet).length)
    }
}
