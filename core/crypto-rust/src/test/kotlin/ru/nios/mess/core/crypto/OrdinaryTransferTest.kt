package ru.nios.mess.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrdinaryTransferTest {
    // Synthetic reference vectors produced independently with Node's crypto module.
    // The test uses no Android runtime, JNI, account, network or production key material.
    private val reference = OrdinaryIdentity(
        71, "f6746f73-2f61-4877-b74b-74689b7b4b17",
        "Xf7dO2vUf2+ijuFdlp1bsOpTd01Ii9r53xxuASSz7yI=", "ypOsFwUYcHHWe4PH/w7+gQjo7EUwV113JoeTM9vavnw=",
    )
    private val code = "BgYGBgYGBgYGBgYGBgYGBgYGBgYGBgYGBgYGBgYGBgY"
    private val backup =
            "CwsLCwsLCwsLCwsLbg2HpLAT1yLS2QO1XzZ+Wif/V2SobBfNc5TPPJkzME4ehJvmTQ/7Tv2QjtvavGKGYVKmr9p3toCGUK" +
            "iPLxPxeuGmDOAkzrVhr134mhWNpJX0PSC80mn/jbzi5laoKOouRutO9USUGh78W8DY5K5qoxM/vMgiwQVwKrZ2BsLYF46q" +
            "5wHTcdQR45hLmpYuLXV5GyxaXPVmH9T3n0GE/QXRKnlUWGXKb/1kNaVYhajyHhwlJf9aj8Rny1moyP/OG10="
    private val oldBackup =
            "DAwMDAwMDAwMDAwMS2RtY4HtK1xK6MMQDQC1xZcM1HKSaSMdD39/QzzXDp1FKbUe2i+P/AH0dQHOuq8AQyCGOK1AoS8xJ5" +
            "JyX7wkTFAQWG2rlqN6N8rVinr4be8TEewARXh97bhZxEvrPd/mtkDVLUrNI7pyqaH9AuQrf7dTvRPDKciThByIomtPBkNH" +
            "BDDtVR5BdbW28417cK3ZVa/mhtjmBXgHVMVp5bEz+XvT1WUfvj18ER87H8kL17ZIibIt/K7ac9+hmoOt"
    private val packet =
            "eyJib2R5Ijoie1widlwiOjEsXCJjaGF0XCI6NjMsXCJzZW5kZXJcIjo3MSxcImVwb2NoXCI6XCJmNjc0NmY3My0yZjYxLT" +
            "Q4NzctYjc0Yi03NDY4OWI3YjRiMTdcIixcImlkXCI6XCI1ZDYwOWZkNS03MzU5LTQ5NjEtYTEzMi1kYzg1NTUzNTJlYTNc" +
            "IixcInJlcGx5XCI6bnVsbCxcImVkaXRcIjpudWxsLFwiZXBoZW1lcmFsXCI6XCJVS1lVQ2JIZDBESmVteGEzQU9jWjZYY3" +
            "NCd0FMRzlkNGJwQjhaVDBnU1YwPVwiLFwiYm94ZXNcIjp7XCI3MVwiOntcImVwb2NoXCI6XCJmNjc0NmY3My0yZjYxLTQ4" +
            "NzctYjc0Yi03NDY4OWI3YjRiMTdcIixcImJveFwiOlwiRFEwTkRRME5EUTBORFEwTjAzWFlQd1RNcU1qOStNZW9XRGlCcU" +
            "xUbS83MnNJZ2thRXN3TW8vWld5OHBZZDZWaGE1Si9lajdjOGpVaHJadTNcIn19LFwiY2lwaGVyXCI6XCJEZzRPRGc0T0Rn" +
            "NE9EZzRPeFFIUVpyS3pGaHVaVXk1OXVlT0FHSUJNWUIycFdILzNSdkNRK0FzOUVpQXNlWW1ZYmNvY2Nmby9TTnFZbmdMMX" +
            "E1NHBiQVZFUXB6YVA0UUZnZkE9XCJ9Iiwic2lnbmF0dXJlIjoiell1bmN0akZUWkZ1S0VKOVdxK2FLM1NzNlZtc05UbGtl" +
            "TWpaQWFEU3QvcjY1dTg0a2JTZ1NmNjlRN1Rhd3JlNExJYXNIZFdtT1Vib0FZeUVobjlERGc9PSJ9"

    private fun StoredIdentityKeys.pub(owner: Long) = OrdinaryIdentity(owner, epoch, dhPublicB64, edPublicB64)

    @Test
    fun opensFlutterFormatBackupAndSignedHistory() {
        val keys = OrdinaryBackup.restore(reference, backup, code)
        assertTrue(keys.registeredOnServer)
        assertEquals("1E58 8BB8 8D5E 946C DB0D F123 9BF7 F5CF 1733 5183 5C80 C46D B9E3 4530 6549 B340", reference.fingerprint())
        assertTrue(reference.matches(keys))
        assertEquals(code, OrdinaryBackup.code(keys))
        val message = OrdinaryMessage(packet, 63, 71, null, null)
        assertEquals("Привет из архива 💬", message.open(71, keys, reference.ed))
        assertTrue(runCatching { message.open(71, keys, reference.dh) }.isFailure)
        assertTrue(runCatching { OrdinaryMessage(packet, 65, 71, null, null) }.isFailure)
        assertTrue(runCatching { OrdinaryMessage(packet, 63, 71, 2, null) }.isFailure)
    }

    @Test
    fun supportsExistingAndroidVaultAndRejectsMismatchedSeed() {
        val keys = OrdinaryBackup.restore(reference, oldBackup, code)
        assertTrue(reference.matches(keys))
        val wrong = reference.copy(ed = reference.dh)
        assertTrue(runCatching { OrdinaryBackup.restore(wrong, oldBackup, code) }.isFailure)
    }

    @Test
    fun wrongAccountCodeOrDamagedBackupFails() {
        val foreign = reference.copy(userId = 72)
        assertTrue(runCatching { OrdinaryBackup.restore(foreign, backup, code) }.isFailure)
        assertTrue(runCatching { OrdinaryBackup.restore(reference, backup, "A".repeat(43)) }.isFailure)
        val damaged = "Z" + backup.drop(1)
        assertTrue(runCatching { OrdinaryBackup.restore(reference, damaged, code) }.isFailure)
    }

    @Test
    fun firstDeviceRegistrationIsRecoverableAndSigned() {
        val fresh = OrdinaryBackup.create(42)
        assertFalse(fresh.registeredOnServer)
        val id = fresh.pub(42)
        OrdinaryWire.verify(
            id.ed, "niosmess-register-v1:42:${id.epoch}:${id.dh}:${id.ed}:${fresh.backupB64}",
            fresh.registerSignatureB64,
        )
        val restored = OrdinaryBackup.restore(id, fresh.backupB64, OrdinaryBackup.code(fresh))
        assertTrue(restored == fresh.copy(registeredOnServer = true))
    }

    @Test
    fun pairingRequiresCorrectAccountTargetAndVerifiedBackupAndIsSingleUse() {
        val keys = OrdinaryBackup.restore(reference, backup, code)
        val request = OrdinaryPairing(71)
        val other = OrdinaryPairing(71)
        val invitation = request.code()
        assertTrue(invitation.startsWith("niosmess-e2e:"))
        assertTrue(runCatching { OrdinaryPairing.approve(72, keys, invitation) }.isFailure)
        val reply = OrdinaryPairing.approve(71, keys, invitation)
        val body = "niosmess-pair-v1:71:${request.requestId}:${request.targetKey}:${reply.packet}"
        OrdinaryWire.verify(reference.ed, body, reply.signature)
        assertTrue(runCatching { other.receive(reply.packet, reference, backup) }.isFailure)
        other.close()
        assertTrue(runCatching { other.code() }.isFailure)
        assertTrue(runCatching { request.receive(reply.packet, reference, "bad") }.isFailure)
        assertTrue(request.receive(reply.packet, reference, backup) == keys)
        assertTrue(runCatching { request.receive(reply.packet, reference, backup) }.isFailure)
    }

    @Test
    fun bothParticipantsCanOpenReplyAndNotesAreSelfOnly() {
        val alice = OrdinaryBackup.create(1).copy(registeredOnServer = true)
        val bob = OrdinaryBackup.create(2).copy(registeredOnServer = true)
        val raw = OrdinaryMessage.seal(5, 1, alice, bob.pub(2), 8, "Привет")
        val message = OrdinaryMessage(raw, 5, 1, 8, null)
        assertEquals("Привет", message.open(1, alice, alice.edPublicB64))
        assertEquals("Привет", message.open(2, bob, alice.edPublicB64))
        val note = OrdinaryMessage.seal(6, 1, alice, alice.pub(1), null, "Заметка")
        val saved = OrdinaryMessage(note, 6, 1, null, null)
        assertEquals("Заметка", saved.open(1, alice, alice.edPublicB64))
        assertTrue(runCatching { saved.open(2, bob, alice.edPublicB64) }.isFailure)
    }
}
