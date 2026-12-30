package ru.nios.mess.core.data

import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class HistoryCipherTest {
    private val cipher = HistoryCipher.random()
    private val master = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val message = MessageEntity(
        123, 42, 7, "Иван", "file", "Сообщение 🔒\nстрока 2", true, true,
        44, "https://example.test/секрет", "{}", false, null, null, """{"key":"Ключ"}""",
    )
    private val chat = ChatEntity(
        42, false, "direct", "Иван", null, null, message.text, null,
        10, 1, 2, false, false, null, false, false, true, 7,
    )

    @Test fun wrappedKeyReopensEveryProtectedColumn() {
        val stored = cipher.storeMessage(message)
        val preview = cipher.storeChat(chat)
        assertFalse(stored.text.contains(message.text))
        assertNotEquals(message.attachment, stored.attachment)
        assertNotEquals(message.mediaUrl, stored.mediaUrl)
        assertNotEquals(chat.lastMessagePreview, preview.lastMessagePreview)
        assertNotEquals(stored.text, cipher.storeMessage(message).text)
        val reopened = HistoryCipher.unwrap(master, cipher.wrap(master))
        assertEquals(message, reopened.readMessage(stored))
        assertEquals(chat, reopened.readChat(preview))
    }

    @Test fun corruptedOrSubstitutedValuesCannotBecomeDisplayText() {
        val stored = cipher.storeMessage(message)
        val corrupted = Base64.getDecoder().decode(stored.text)
        corrupted[corrupted.lastIndex] = (corrupted.last().toInt() xor 1).toByte()
        for (invalid in listOf(
            stored.copy(text = Base64.getEncoder().encodeToString(corrupted)),
            stored.copy(id = 124),
            stored.copy(chatId = 43),
            stored.copy(attachment = stored.mediaUrl),
        )) {
            assertThrows(GeneralSecurityException::class.java) { cipher.readMessage(invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) { cipher.readMessage(message) }
        assertThrows(GeneralSecurityException::class.java) { HistoryCipher.random().readMessage(stored) }
        assertThrows(GeneralSecurityException::class.java) {
            cipher.readChat(chat.copy(lastMessagePreview = stored.text))
        }
    }

    @Test fun preserveNullAndEmptyValuesAndEraseDeletedPayloads() {
        val empty = message.copy(text = "", attachment = "", mediaUrl = null)
        assertEquals(empty, cipher.readMessage(cipher.storeMessage(empty)))
        val deleted = cipher.storeMessage(message.copy(isDeleted = true))
        assertEquals("", deleted.text)
        assertNull(deleted.mediaUrl)
        assertNull(deleted.attachment)
        assertEquals(deleted, cipher.readMessage(deleted))
    }

    @Test fun oldRowsDisplaySafelyAfterMigrationWithoutGuessingEncryptionByPrefix() {
        val original = """nios:location:1:{"active":false}"""
        val fields = cipher.sealFields(message.chatId, message.id, original, null, null)
        val decoded = cipher.readMessage(message.copy(text = fields.text, mediaUrl = null, attachment = null))
        val preview = cipher.readChat(chat.copy(lastMessagePreview = cipher.sealPreview(chat.id, original)))
        assertEquals("Передача завершена", decoded.text)
        assertEquals(decoded.text, preview.lastMessagePreview)
        val literal = message.copy(text = fields.text)
        assertEquals(literal, cipher.readMessage(cipher.storeMessage(literal)))
    }
}
