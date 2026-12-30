package ru.nios.mess.core.crypto

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OrdinaryAttachmentTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun opensOriginalFlutterHistoryOnBothDevices() {
        // Synthetic Python cryptography vector from Flutter test/fixtures/ordinary_e2ee_vectors.json.
        val packet =
            "eyJib2R5Ijoie1widlwiOjEsXCJjaGF0XCI6MTEsXCJzZW5kZXJcIjoxLFwiZXBvY2hcIjpcIjAwMDAwMDAwLTAwMDAtNDAwMC" +
            "04MDAwLTAwMDAwMDAwMDAwMVwiLFwiaWRcIjpcIjAwMDAwMDAwLTAwMDAtNDAwMC04MDAwLTAwMDAwMDAwMDA5OVwiLFwicmVw" +
            "bHlcIjpudWxsLFwiZWRpdFwiOm51bGwsXCJlcGhlbWVyYWxcIjpcIks5T1ZCR0VnTGlRdks2NkR3SGNSblZ1a3JqQUZnOWZydD" +
            "VJN0ltMkZNME09XCIsXCJib3hlc1wiOntcIjFcIjp7XCJlcG9jaFwiOlwiMDAwMDAwMDAtMDAwMC00MDAwLTgwMDAtMDAwMDAw" +
            "MDAwMDAxXCIsXCJib3hcIjpcIk1qSXlNakl5TWpJeU1qSXl0WWEzcXU4MDZhcU1GZGZTWXJBaFJZdENXUThMUHltZVJFdWh5UU" +
            "Ryem9mY2dENTZZc3dJWUcrdVNGRktDNGRRXCJ9LFwiM1wiOntcImVwb2NoXCI6XCIwMDAwMDAwMC0wMDAwLTQwMDAtODAwMC0w" +
            "MDAwMDAwMDAwMDNcIixcImJveFwiOlwiTXpNek16TXpNek16TXpNekl2VGpwMWxrL1FHcU9CajJzU2s0MWMzck9BaXUzMXYzMG" +
            "crU1lmcmF4MGg5aXhacmtXckNERHlEeE9SbDYxdllcIn19LFwiY2lwaGVyXCI6XCJQRHc4UER3OFBEdzhQRHc4Uk13MTY3Y2hk" +
            "UXQ1djZyc2dZTjJZV3hId1JYd250SGZDT2dSSW5Id0VqWENXODVPOUcyTTRyTGtRTE8wMkpOQzZtUnZpdHNrT3pEQ2p6bnlHYk" +
            "RURkFId1B1NjN2THVGckd5dnVzV1pGVTk2eTF1VFFQek5nWmJGVmhUMEZyWUFXcHdwMFJSdWtYWkFJL0VOM2ZwdlNGQS9lQ2Ew" +
            "RXN1cUdyMWpBbFozTjV3NUpUdnpqRDdmR29NeFFPYmhqMTJmYXB3ODZmMUdtQmh0UHR2SGJ0b09oNkN5b3c1Ni9JZ2VcIn0iLC" +
            "JzaWduYXR1cmUiOiI3dlpSaWJJZUZ4VTFnYjBQbGszbStxa01wZTZQWlFvS1ZKcVlqMndaRExDYmxWamhLQXJyUjNNWndrRHJE" +
            "SmdQK2J3bmxvdjFpMEZnd1JyOURORExDQT09In0="
        val senderEd = "Zr5+Myx6RTMyvZ0Kf32wVfXF7xoGraZtmLOftoEMRzo="
        val message = OrdinaryMessage(packet, 11, 1, null, null)
        for (owner in listOf(1L, 3L)) {
            val keys = OrdinaryBackup.create(owner).copy(
                epoch = "00000000-0000-4000-8000-00000000000$owner",
                dhPrivateB64 = ByteArray(32) { owner.toByte() }.b64(),
            )
            val body = message.openBody(owner, keys, senderEd)
            assertEquals("Привет со второго устройства", body.text)
            val attachment = requireNotNull(body.attachment)
            assertEquals("sample.txt", attachment.name)
            assertEquals(ByteArray(32) { 66 }.b64(), attachment.fileKey)
            assertEquals("media", attachment.mediaKind)
        }
    }

    @Test
    fun encryptedReplyAndEditKeepMetadataAndRejectForeignContext() {
        val sender = OrdinaryBackup.create(1).copy(registeredOnServer = true)
        val recipient = OrdinaryBackup.create(2)
        val peer = OrdinaryIdentity(2, recipient.epoch, recipient.dhPublicB64, recipient.edPublicB64)
        val key = OrdinaryFileCrypto.generateKey()
        val attachment = OrdinaryAttachment(key, "Звук.ogg", 99L, "voice", "audio/ogg")
        val packet = OrdinaryMessage.seal(5, 1, sender, peer, 9, "", attachment, editId = 12)
        val message = OrdinaryMessage(packet, 5, 1, 9, 12)
        assertEquals(OrdinaryBody("", attachment), message.openBody(1, sender, sender.edPublicB64))
        assertEquals(attachment, message.openBody(2, recipient, sender.edPublicB64).attachment)
        assertEquals("", message.open(2, recipient, sender.edPublicB64))
        assertFalse(packet.packet().string("body").contains(key))
        assertFalse(attachment.toString().contains(key))
        assertThrows(IllegalArgumentException::class.java) { OrdinaryMessage(packet, 5, 1, 9, null) }
        assertThrows(IllegalArgumentException::class.java) {
            message.openBody(2, recipient.copy(ownerId = 7), sender.edPublicB64)
        }
        assertThrows(IllegalArgumentException::class.java) { message.openBody(2, recipient, peer.ed) }
    }

    @Test
    fun mapsOnlyAuthenticatedFieldsAndRejectsBadKeys() {
        val key = OrdinaryFileCrypto.generateKey()
        val content = buildJsonObject {
            put("text", "подпись")
            put("name", "clip.mp4")
            put("file_key", key)
            put("size", 77)
            put("media_kind", "circle")
        }
        assertEquals(content, OrdinaryBody.decode(content).encode())
        val sticker = buildJsonObject { put("id", 1) }
        val body = OrdinaryBody("", sticker = sticker)
        assertEquals(body, OrdinaryBody.decode(body.encode()))
        assertThrows(IllegalArgumentException::class.java) {
            OrdinaryBody.decode(buildJsonObject { put("text", ""); put("file_key", "YQ==") })
        }
        assertThrows(IllegalArgumentException::class.java) { OrdinaryAttachment(key, size = -1) }
    }

    @Test
    fun readsFlutterNistVectorAndRejectsModifiedBlobs() {
        fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val key = hex("82c4f12eeec3b2d3d157b0f992d292b237478d2cecc1d5f161389b97f999057a").b64()
        val blob = hex("7b40b20f5f397177990ef2d1ec8e05a0471d6b43a59ca5335f113ddeafc62373cac2f5951bb9165249")
        val expected = hex("982a296ee1cd7086afad976945")
        assertArrayEquals(expected, OrdinaryFileCrypto.decrypt(blob, key))
        val encrypted = folder.newFile().also { it.writeBytes(blob) }
        val output = File(folder.root, "plain")
        OrdinaryFileCrypto.decryptFile(encrypted, output, key)
        assertArrayEquals(expected, output.readBytes())
        for (index in listOf(0, 12, blob.lastIndex)) {
            val damaged = blob.clone().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows(javax.crypto.BadPaddingException::class.java) { OrdinaryFileCrypto.decrypt(damaged, key) }
            encrypted.writeBytes(damaged)
            val rejected = File(folder.root, "rejected")
            assertThrows(org.bouncycastle.crypto.InvalidCipherTextException::class.java) {
                OrdinaryFileCrypto.decryptFile(encrypted, rejected, key)
            }
            assertFalse(rejected.exists())
            assertEquals(2, folder.root.listFiles()!!.size)
        }
        assertThrows(IllegalArgumentException::class.java) { OrdinaryFileCrypto.decryptFile(encrypted, output, key) }
        assertArrayEquals(expected, output.readBytes())
    }

    @Test
    fun fileAndByteArrayFormatsInteroperateAcrossChunkBoundaries() {
        val key = OrdinaryFileCrypto.generateKey()
        for (size in listOf(0, 1, 65535, 65536, 131073)) {
            val plain = ByteArray(size) { it.toByte() }
            val source = folder.newFile().also { it.writeBytes(plain) }
            val sealed = File(folder.root, "sealed-$size")
            OrdinaryFileCrypto.encryptFile(source, sealed, key)
            val blob = sealed.readBytes()
            assertEquals(size + 28, blob.size)
            assertArrayEquals(plain, OrdinaryFileCrypto.decrypt(blob, key))
            val another = OrdinaryFileCrypto.encrypt(plain, key)
            assertTrue(!blob.contentEquals(another))
            sealed.writeBytes(another)
            val output = File(folder.root, "plain-$size")
            OrdinaryFileCrypto.decryptFile(sealed, output, key)
            assertArrayEquals(plain, output.readBytes())
        }
    }
}
