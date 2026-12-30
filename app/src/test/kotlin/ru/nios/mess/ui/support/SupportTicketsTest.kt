package ru.nios.mess.ui.support

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SupportTicketsTest {
    private val ticket = SupportTicket(7, "Доступ", "open")

    @Test fun listSupportsBothContractsAndPreservesResolution() {
        val rows = """[{"id":7,"subject":"Доступ","status":"resolved","resolution":"Готово"}]"""
        val bare = Json.parseToJsonElement(rows).ticketList(2)
        val wrapped = Json.parseToJsonElement("""{"tickets":$rows,"spam_block":null}""").ticketList(2)
        assertEquals(bare, wrapped)
        assertTrue(bare.single().closed)
        assertEquals("Готово", bare.single().resolution)
        assertTrue(runCatching { Json.parseToJsonElement("""{"error":"offline"}""").ticketList(2) }.isFailure)
    }

    @Test fun payloadsContainOnlyTypedFieldsAndTheirRoutingInformation() {
        val request = ticketPayload(" Доступ ", " Вопрос ", false)
        assertEquals(Json.parseToJsonElement(
            """{"ticket_type":"support","subject":"Доступ","body":"Вопрос"}"""), request)
        assertEquals("copyright", ticketPayload("a", "b", true)["ticket_type"]?.jsonPrimitive?.content)
        assertEquals(Json.parseToJsonElement("""{"ticket_id":7,"body":"Ответ"}"""), ticket.replyPayload(" Ответ "))
    }

    @Test fun creationRequiresPositiveIdAndKeepsTheSubmittedMessage() {
        val request = ticketPayload("Доступ", "Вопрос", false)
        val receipt = Json.parseToJsonElement("""{"ticket_id":7,"status":"open"}""")
        assertEquals(ticket.copy(body = "Вопрос"), receipt.createdTicket(2, request))
        for (invalid in listOf("""{"ok":true}""", """{"ticket_id":0}""", """{"ticket_id":7,"error":"failed"}""")) {
            assertTrue(runCatching { Json.parseToJsonElement(invalid).createdTicket(2, request) }.isFailure)
        }
    }

    @Test fun rejectsCrossAccountAndCrossTicketDetails() {
        for (invalid in listOf(
            """{"id":8}""", """{"id":7,"user_id":3}""",
            """{"ticket":{"id":7,"messages":[{"sender_role":"user","sender_id":3,"body":"a"}]}}""",
            """{"ticket":{"id":7,"messages":[{"sender_role":"support","ticket_id":8,"body":"a"}]}}""",
        )) assertTrue(runCatching { Json.parseToJsonElement(invalid).ticketDetails(2, ticket) }.isFailure)
        val valid = Json.parseToJsonElement(
            """{"ticket":{"id":7,"messages":[{"sender_role":"support","sender_id":3,"body":"Ответ"}]}}""")
        assertEquals(listOf(TicketMessage(true, "Ответ")), valid.ticketDetails(2, ticket).messages)
    }

    @Test fun enforcesLengthAndClosedStatusBeforeSending() {
        ticketPayload("a".repeat(160), "b".repeat(8000), false)
        assertTrue(runCatching { ticketPayload("a".repeat(161), "ok", false) }.isFailure)
        assertTrue(runCatching { ticketPayload("a", "b".repeat(8001), false) }.isFailure)
        assertTrue(runCatching { ticket.replyPayload("  ") }.isFailure)
        assertTrue(runCatching { ticket.copy(status = "closed").replyPayload("ok") }.isFailure)
    }
}
