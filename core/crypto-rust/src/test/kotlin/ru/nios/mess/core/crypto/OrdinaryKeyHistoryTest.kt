package ru.nios.mess.core.crypto

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OrdinaryKeyHistoryTest {
    private val session = StoredSession(userId = 71, messengerToken = "fixture")
    private fun keys(owner: Long = 71) = OrdinaryBackup.create(owner).copy(registeredOnServer = true)
    private fun StoredIdentityKeys.publicKey() = OrdinaryIdentity(71, epoch, dhPublicB64, edPublicB64)

    @Test
    fun pairingKeepsLocalEpochForReceivedMessagesAndNotesAfterRestart() {
        val old = keys()
        val friend = keys(72)
        val received = OrdinaryMessage.seal(6, 72, friend, old.publicKey(), null, "Раньше")
        val saved = OrdinaryMessage.seal(7, 71, old, old.publicKey(), null, "Заметка")
        // A pre-upgrade vault has neither an explicit identity owner nor an archive.
        val legacy = session.copy(identity = old.copy(ownerId = null))
        val previous = Json.decodeFromString<StoredSession>(Json.encodeToString(legacy))
        val current = keys()
        val pairing = OrdinaryPairing(71)
        val reply = OrdinaryPairing.approve(71, current, pairing.code())
        val imported = pairing.receive(reply.packet, current.publicKey(), current.backupB64)
        val persisted = Json.encodeToString(previous.withIdentity(imported))
        val restored = Json.decodeFromString<StoredSession>(persisted)
        assertEquals(listOf(current.epoch, old.epoch), restored.decryptionKeys().map { it.epoch })
        val retired = requireNotNull(restored.decryptionKey(old.epoch))
        assertFalse(retired.registeredOnServer)
        assertFalse(persisted.contains(old.backupKeyB64))
        assertFalse(persisted.contains(old.edSeedB64))
        assertTrue(runCatching { OrdinaryBackup.code(retired) }.isFailure)
        assertEquals("Раньше", OrdinaryMessage(received, 6, 72, null, null).open(71, retired, friend.edPublicB64))
        assertEquals("Заметка", OrdinaryMessage(saved, 7, 71, null, null).open(71, retired, retired.edPublicB64))
        val fresh = OrdinaryMessage.seal(7, 71, requireNotNull(restored.identity), current.publicKey(), null, "Сейчас")
        val active = requireNotNull(restored.decryptionKey(current.epoch))
        assertEquals("Сейчас", OrdinaryMessage(fresh, 7, 71, null, null).open(71, active, active.edPublicB64))
    }

    @Test
    fun registrationAndRepeatedRestoreKeepOneEntryPerEpoch() {
        val pending = OrdinaryBackup.create(71)
        val first = session.withIdentity(pending)
        assertSame(pending, first.identity)
        val registered = first.withIdentity(pending.copy(registeredOnServer = true))
        val second = keys()
        val third = keys()
        val updated = registered.withIdentity(second).withIdentity(third)
        val restored = OrdinaryBackup.restore(third.publicKey(), third.backupB64, OrdinaryBackup.code(third))
        assertEquals(updated, updated.withIdentity(restored))
        assertEquals(
            listOf(second.epoch, third.epoch, pending.epoch),
            updated.withIdentity(second).decryptionKeys().map { it.epoch },
        )
        val otherDevice = OrdinaryPairing(71)
        val reply = OrdinaryPairing.approve(71, requireNotNull(updated.identity), otherDevice.code())
        assertEquals(third, otherDevice.receive(reply.packet, third.publicKey(), third.backupB64))
    }

    @Test
    fun lostRegistrationReplyDoesNotDiscardARecipientKeyAfterRotation() {
        val pending = OrdinaryBackup.create(71)
        val oldSession = session.withIdentity(pending)
        val current = keys()
        val restored = oldSession.withIdentity(current)
        val retired = requireNotNull(restored.decryptionKey(pending.epoch))
        assertEquals(pending.dhPrivateB64, retired.dhPrivateB64)
        assertTrue(runCatching { restored.withIdentity(retired) }.isFailure)
        assertTrue(runCatching { restored.withIdentity(current.copy(ownerId = null, epoch = pending.epoch)) }.isFailure)
        val legacy = session.copy(identity = pending.copy(ownerId = null))
        val confirmed = legacy.withIdentity(pending.copy(ownerId = null, registeredOnServer = true))
        assertEquals(71L, confirmed.identity?.ownerId)
        assertEquals(1, confirmed.decryptionKeys().size)
    }

    @Test
    fun rejectsAccountAndEpochConflictsWithoutReplacingTheRing() {
        val old = keys()
        val current = keys()
        val updated = session.withIdentity(old).withIdentity(current)
        assertTrue(runCatching { updated.withIdentity(keys(72)) }.isFailure)
        assertTrue(runCatching { updated.withIdentity(keys().copy(epoch = old.epoch)) }.isFailure)
        assertTrue(runCatching { updated.withIdentity(keys().copy(epoch = current.epoch)) }.isFailure)
        val foreign = updated.copy(userId = 72)
        assertTrue(foreign.decryptionKeys().isEmpty())
        assertNull(foreign.decryptionKey(old.epoch))
        assertTrue(runCatching { foreign.withIdentity(keys(72)) }.isFailure)
        assertNull(updated.decryptionKey("missing"))
        assertEquals(listOf(current.epoch, old.epoch), updated.decryptionKeys().map { it.epoch })
    }

    @Test
    fun pendingMessagesSupportOldOutboxAndRetainRetryMetadata() {
        val old = Json.decodeFromString<PendingMessage>("""{"chatId":9,"text":"Текст","replyTo":null}""")
        assertNull(old.sealedPacket)
        assertNull(old.attachment)
        val updated = old.copy(sealedPacket = "packet", attachment = """{"name":"файл"}""")
        assertEquals(updated, Json.decodeFromString<PendingMessage>(Json.encodeToString(updated)))
    }
}
