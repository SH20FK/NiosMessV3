package ru.nios.mess.ui.chats

import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.data.ChatAttachment
import ru.nios.mess.core.data.MediaTransport
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.data.fileInfo

class AttachmentPresentationTest {
    private val message = MessageEntity(1, 2, 3, "Аня", "media", "", false, false,
        null, "files/photo.jpg", "{}", false, "2026-03-01T10:00:00Z", null)

    @Test fun oldMessagesUseNameOrSubtypeWhenMimeIsMissing() {
        assertEquals(AttachmentKind.Image, ChatAttachment("снег.JPEG").previewKind("media"))
        assertEquals(AttachmentKind.Audio, ChatAttachment("трек.ogg").previewKind("media"))
        assertEquals(AttachmentKind.Video, ChatAttachment("июль.mov").previewKind("media"))
        assertEquals(AttachmentKind.Voice, ChatAttachment("звук.m4a", "audio/mp4").previewKind("voice"))
        assertEquals(AttachmentKind.Circle, ChatAttachment("clip.mp4", kind = "circle").previewKind("media"))
        assertEquals(AttachmentKind.File, ChatAttachment("photo.jpg.zip").previewKind("media"))
    }

    @Test fun deletedAndNonMediaMessagesHaveNoDownload() {
        assertFalse(message.copy(isDeleted = true).hasMediaAttachment())
        assertFalse(message.copy(msgType = "text", mediaUrl = null).hasMediaAttachment())
        assertFalse(message.copy(msgType = "sticker").hasMediaAttachment())
        assertTrue(message.hasMediaAttachment())
        assertNotNull(message.copy(mediaUrl = null).attachmentProblem(ChatAttachment("photo.jpg")))
        val encrypted = message.copy(isE2ee = true)
        assertNotNull(encrypted.attachmentProblem(encrypted.fileInfo()))
    }

    @Test fun unknownAndExactLimitSizesAreAllowed() {
        val maxBytes = MediaTransport.MAX_FILE_BYTES.toLong()
        assertNull(message.attachmentProblem(message.fileInfo()))
        assertNull(message.attachmentProblem(ChatAttachment("a", size = maxBytes)))
        assertNotNull(message.attachmentProblem(ChatAttachment("a", size = maxBytes + 1)))
        assertNotNull(message.attachmentProblem(ChatAttachment("a", size = 0)))
        assertEquals("Размер неизвестен", attachmentSize(null))
        assertEquals("100 Б", attachmentSize(100))
        assertTrue(attachmentSize(1024).endsWith("КиБ"))
        assertTrue(attachmentSize(maxBytes).endsWith("МиБ"))
    }
}
