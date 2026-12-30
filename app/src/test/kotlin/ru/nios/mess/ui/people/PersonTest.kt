package ru.nios.mess.ui.people

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.data.ChatEntity

class PersonTest {
    private val source = Json.parseToJsonElement("""
        {"id":35,"username":"@new.name","display_name":"Анна","avatar_url":"/avatars/a.jpg",
         "is_online":true,"bio":"Профиль","phone_number":null,"birthday":"not-a-date",
         "working_hours":{"tue":[["10:00","14:30"]],"mon":[["19:00","09:00"]]},
         "email":"private","public_key":"unused"}
    """).jsonObject
    private val chat = ChatEntity(
        id = 100L, isSaved = false, chatType = "direct", name = "Анна", username = "old.name",
        avatarUrl = null, lastMessagePreview = "Личное сообщение", lastMessageTime = null,
        lastMessageTimestamp = 0, unreadCount = 0, membersCount = 2, isSecret = false, isPinned = false,
        pinnedAt = null, isArchived = false, notificationsMuted = false, isOnline = false, partnerUserId = 35L,
    )

    @Test fun canonicalUsernameAndVisibleDetailsOnly() {
        val person = source.toPerson(35L)
        assertEquals("new.name", person.identity.username)
        assertEquals(listOf("О себе" to "Профиль", "Часы работы" to "Вт  10:00–14:30"), person.fields)
        assertTrue(person.online)
        assertTrue(runCatching { source.toPerson(100L) }.isFailure)
        val blocked = person.withBlock(true)
        assertFalse(blocked.online)
        assertNull(blocked.identity.avatar)
        assertTrue(blocked.fields.isEmpty())
    }

    @Test fun liftingOwnBlockKeepsPeerRestrictions() {
        val blocked = Json.parseToJsonElement("""
            {"id":35,"username":"new.name","is_blocked_by_user":true,"is_blocked_by_me":true,
             "is_online":true,"bio":"Скрыто","avatar_url":"/avatars/a.jpg"}
        """).jsonObject.toPerson()
        assertTrue(blocked.fields.isEmpty())
        assertNull(blocked.identity.avatar)
        assertFalse(blocked.online)
        assertTrue(blocked.withBlock(false).blocked)
        assertFalse(blocked.withBlock(false).blockedByMe)
    }

    @Test fun reportUsesOnlyReasonAndOrdinaryDirectIdentifiers() {
        val person = source.toPerson()
        assertEquals(Json.parseToJsonElement("""
            {"chat_id":100,"reported_user_id":35,"reason":"spam","message_ids":[]}
        """), person.reportRequest(7L, chat, ReportReason.Spam))
        listOf(chat.copy(isSecret = true), chat.copy(isSaved = true), chat.copy(chatType = "group"),
            chat.copy(partnerUserId = 7L), chat.copy(id = 0)).forEach {
            assertTrue(runCatching { person.reportRequest(7L, it, ReportReason.Spam) }.isFailure)
        }
        assertFalse(person.canReport(35L))
        assertFalse(person.copy(identity = person.identity.copy(username = "SuPport")).canReport(7L))
    }
}
