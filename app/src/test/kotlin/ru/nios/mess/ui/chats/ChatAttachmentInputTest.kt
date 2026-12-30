package ru.nios.mess.ui.chats

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.data.MediaTransport.Companion.MAX_FILE_BYTES
import java.io.ByteArrayInputStream

class ChatAttachmentInputTest {
    @Test fun ignoresPathsAndDirectionOverrides() {
        assertEquals("invoice.pdf", attachmentDisplayName("../hidden\\invo\u202Eice\r\n.pdf"))
        assertEquals("Вложение", attachmentDisplayName("../.."))
        assertEquals("Вложение", attachmentDisplayName(null))
        assertTrue(attachmentDisplayName("a".repeat(300) + ".pdf").endsWith(".pdf"))
    }

    @Test fun allowsExactlyTheTransportLimit() = runBlocking {
        val bytes = ByteArray(MAX_FILE_BYTES).apply { this[lastIndex] = 9 }
        assertArrayEquals(bytes, bytes.inputStream().readAttachmentBytes())
    }

    @Test fun rejectsOversizeWithoutReadingTheRest() {
        val stream = ByteArrayInputStream(ByteArray(MAX_FILE_BYTES + 100))
        assertThrows(AttachmentTooLarge::class.java) { runBlocking { stream.readAttachmentBytes() } }
        assertEquals(99, stream.available())
    }

    @Test fun rejectsEmptyData() {
        assertThrows(EmptyAttachment::class.java) { runBlocking { ByteArray(0).inputStream().readAttachmentBytes() } }
    }
}
