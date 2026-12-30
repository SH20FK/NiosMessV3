package ru.nios.mess.ui.chats

import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.data.MessageEntity

class MessagePresentationTest {
    private val message = MessageEntity(1, 2, 3, "Даша", "text", "Привет!\nКак дела?", false,
        false, null, null, "{}", false, "2026-01-02T09:30:00", null)

    @Test fun fragmentRequiresMatchingSource() {
        val excerpt = "Привет!\nКак"
        val body = "Всё хорошо"
        val sent = withExcerpt(body, excerpt)
        assertEquals("> Привет!\n> Как\n\nВсё хорошо", sent)
        assertEquals(ReplyContent(body, excerpt), splitReply(sent, message))
        assertEquals(ReplyContent(sent), splitReply(sent, null))
        assertEquals(ReplyContent(sent), splitReply(sent, message.copy(text = "Другой текст")))
        assertEquals(ReplyContent(sent), splitReply(sent, message.copy(isDeleted = true)))
        assertEquals(body, withExcerpt(body, null))
    }

    @Test fun groupOnlyNearbyMessagesFromSameSender() {
        assertTrue(consecutive(message, message.copy(sentAt = "2026-01-02T09:35:00Z")))
        assertFalse(consecutive(message, message.copy(sentAt = "2026-01-02T09:35:01Z")))
        assertFalse(consecutive(message, message.copy(senderId = 4)))
        assertFalse(consecutive(message, message.copy(sentAt = null)))
    }

    @Test fun profileLinksAreOnlyRecognizedOnTheNiosHost() {
        assertEquals("eva", searchTerm("https://ni-os.ru/u/eva/"))
        assertEquals("eva", searchTerm("  @eva "))
        val other = "https://ni-os.ru.example.org/u/eva"
        assertEquals(other, searchTerm(other))
        assertEquals("Встреча в пятницу", searchTerm("Встреча в пятницу"))
    }

    @Test fun timestampsAndGroupingUseTheSameInstant() {
        val utc = messageInstant("2026-01-02T09:30:00Z")
        assertNotNull(utc)
        assertEquals(utc, messageInstant("2026-01-02 09:30:00"))
        assertEquals(utc, messageInstant("2026-01-02T12:30:00+03:00"))
        assertNull(messageInstant("bad"))
        val times = MessageTimes(java.time.ZoneId.of("Asia/Yekaterinburg"))
        assertEquals("00:30", times["2026-01-02T19:30:00Z"].label)
        assertEquals(java.time.LocalDate.of(2026, 1, 3), times["2026-01-02T19:30:00Z"].day)
    }
}
