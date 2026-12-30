package ru.nios.mess.ui.chats

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.ui.people.ReportReason

class MessageReportTest {
    private val chat = ChatEntity(7, false, "direct", "Алёна", null, null, "", null,
        0, 0, 2, false, false, null, false, false, false, 42)
    private val message = MessageEntity(10, 7, 42, "Алёна", "text", "> Цитата\n\nТекст", true,
        true, 9, null, "{}", false, null, null)

    @Test fun noTextLeavesTheDeviceWithoutConsent() {
        val ordinary = message.copy(isE2ee = false, e2eeDecrypted = false)
        val attachment = message.copy(msgType = "media", mediaUrl = "private-url", attachment = "key")
        for (reviewed in listOf(message, ordinary, attachment, message.copy(e2eeDecrypted = false))) {
            val payload = reportRequest(5, chat, reviewed, reviewed, ReportReason.Scam, null)
            assertEquals(Json.parseToJsonElement(
                """{"chat_id":7,"reported_user_id":42,"reason":"scam","message_ids":[10]}"""
            ), payload)
        }
    }

    @Test fun evidenceIsOneExactCopyAndOnlyForTheReviewedMessage() {
        val payload = reportRequest(5, chat, message, message.copy(reactionsJson = """{"👍":2}"""),
            ReportReason.Spam, message.text)!!
        val evidence = payload.getValue("message_evidence").jsonArray.single().jsonObject
        assertEquals(setOf("content", "message_id"), evidence.keys)
        assertEquals(message.text, evidence.getValue("content").jsonPrimitive.content)
        assertEquals(10L, evidence.getValue("message_id").jsonPrimitive.long)
        assertNull(reportRequest(5, chat, message, message, ReportReason.Spam, "другой текст"))
        for (changed in listOf(message.copy(id = 9), message.copy(chatId = 8), message.copy(senderId = 6),
            message.copy(text = "Изменено"), message.copy(isDeleted = true), message.copy(expiresAtMs = 1))) {
            assertNull(reportRequest(5, chat, message, changed, ReportReason.Spam, message.text))
        }
    }

    @Test fun rejectsSavedSecretOwnDeletedPendingExpiredAndForeignChats() {
        for (invalidChat in listOf(chat.copy(isSaved = true), chat.copy(isSecret = true), chat.copy(id = 8))) {
            assertNull(reportRequest(5, invalidChat, message, message, ReportReason.Illegal, null))
        }
        assertFalse(message.canReport(42, chat))
        assertFalse(message.canReport(0, chat))
        assertFalse(message.copy(id = -1).canReport(5, chat))
        assertFalse(message.copy(isDeleted = true).canReport(5, chat))
        assertFalse(message.copy(expiresAtMs = 10L).canReport(5, chat, now = 10L))
    }

    @Test fun rejectsFilesOpaqueContentAndOverlongEvidenceWithoutTruncation() {
        val valid = message.copy(text = "🙃".repeat(64_000))
        assertEquals(valid.text, valid.reportCopy())
        for (unsafe in listOf(
            message.copy(isE2ee = false), message.copy(e2eeDecrypted = false),
            message.copy(attachment = "secret"), message.copy(mediaUrl = "url"),
            message.copy(text = "nios:location:1:{}"), valid.copy(text = valid.text + "x"),
        )) {
            assertNull(unsafe.reportCopy())
            assertNull(reportRequest(5, chat, unsafe, unsafe, ReportReason.Spam, unsafe.text))
        }
    }

    @Test fun successRequiresServerConfirmationAndPositiveReportId() {
        assertTrue(Json.parseToJsonElement("""{"status":"success","report_id":15}""").reportConfirmed())
        for (raw in listOf("null", "[]", "{}", """{"status":"success"}""",
            """{"status":"error","report_id":15}""", """{"status":"success","report_id":0}""")) {
            assertFalse(Json.parseToJsonElement(raw).reportConfirmed())
        }
    }
}
