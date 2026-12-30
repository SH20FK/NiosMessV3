package ru.nios.mess.ui.groups

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ConversationRequestsTest {
    @Test fun publicAndPrivateInvitationsKeepDistinctPayloads() {
        val slug = "team_7"
        for (link in listOf(" @team_7 ", "ni-os.ru/c/team_7", "https://ni-os.ru/join/team_7/")) {
            assertEquals(slug, conversationCode(link))
        }
        assertEquals(buildJsonObject { put("slug", slug) }, invitePayload(slug))
        for (link in listOf("+x-Y", "/u/+x-Y", "https://ni-os.ru/u/%2Bx-Y", "niosmess://w/join/+x-Y")) {
            val code = requireNotNull(conversationCode(link))
            assertEquals("+x-Y", code)
            assertEquals("+x-Y", invitePayload(code)["slug"]?.jsonPrimitive?.content)
            assertEquals("x-Y", invitePayload(code)["invite_token"]?.jsonPrimitive?.content)
        }
    }

    @Test fun ambiguousOrForeignLinksAreRejected() {
        listOf(
            "+", "++code", "a b", "http://ni-os.ru/u/+x", "https://ni-os.ru.example/u/code",
            "https://ni-os.ru@foreign.test/c/ok", "https://foreign.test@ni-os.ru/u/+x",
            "https://ni-os.ru:443/u/+x", "//foreign.test/join/work", "https://ni-os.ru/u/a%2Fb",
            "https://ni-os.ru/u/%252Bhidden", "https://ni-os.ru/join/work?to=other",
            "https://ni-os.ru/u/+abc/def", "niosmess://other/u/+x", "https://ni-os.ru/chat/12",
        ).forEach { assertNull(it, conversationCode(it)) }
    }

    @Test fun groupOnlyInvitesSelectedPeopleOnce() {
        val body = ConversationDetails("  Команда  ", " Тест ", privateChat = true)
            .payload(false, listOf(5L, 7L, 5L))
        assertEquals("Команда", body["name"]?.jsonPrimitive?.content)
        assertEquals("Тест", body["description"]?.jsonPrimitive?.content)
        assertEquals("group", body["chat_type"]?.jsonPrimitive?.content)
        assertEquals(listOf(5L, 7L), body["member_user_ids"]?.jsonArray?.map { it.jsonPrimitive.long })
        assertFalse("comments_enabled" in body)
        val result = Json.parseToJsonElement("""{"failed_user_ids":[7,7,-1,42,null]}""").jsonObject
        assertEquals(setOf(7L), result.failedInvitations(setOf(5L, 7L)))
    }

    @Test fun privateChannelOmitsHiddenSlugAndPreservesCommentsSetting() {
        val form = ConversationDetails(name = "Новости", username = " @news-42 ", comments = false)
        val body = form.payload(true, listOf(1L))
        assertEquals("channel", body["chat_type"]?.jsonPrimitive?.content)
        assertEquals("news-42", body["username"]?.jsonPrimitive?.content)
        assertEquals(false, body["comments_enabled"]?.jsonPrimitive?.boolean)
        assertFalse("member_user_ids" in body)
        assertFalse("username" in form.copy(privateChat = true).payload(true, emptyList()))
        assertFalse(form.copy(name = " X ").valid(true))
        assertFalse(form.copy(username = "@bad.name").valid(true))
    }

    @Test fun previewRequiresAnExpectedChatTypeAndPrivacy() {
        val reply = Json.parseToJsonElement("""{"name":"Team","chat_type":"group","is_private":true}""").jsonObject
        assertEquals("Team", reply.preview("+id").name)
        assertTrue(runCatching { reply.preview("id") }.isFailure)
        val direct = JsonObject(reply + ("chat_type" to JsonPrimitive("direct")))
        assertTrue(runCatching { direct.preview("+id") }.isFailure)
    }
}
