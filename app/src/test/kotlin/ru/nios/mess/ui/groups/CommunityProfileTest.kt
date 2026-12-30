package ru.nios.mess.ui.groups

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CommunityProfileTest {
    private val chat = buildJsonObject {
        put("id", 42)
        put("name", "Новости")
        put("description", "Старый текст")
        put("chat_type", "channel")
        put("is_private", true)
        put("invite_link", "https://ni-os.ru/u/+ABC_2")
        put("share_link", "https://ni-os.ru/u/slug")
        put("auto_delete_seconds", 86400)
        put("comments_enabled", false)
    }

    private val members = buildJsonArray {
        addJsonObject { put("user_id", 1); put("role", "owner") }
        addJsonObject { put("user_id", 2); put("role", "admin") }
        addJsonObject { put("user_id", 3); put("role", "admin") }
        addJsonObject { put("user_id", 4); put("role", "member") }
        addJsonObject { put("user_id", 5); put("role", "member"); put("username", "@SupportBot") }
        addJsonObject { put("user_id", 6); put("role", "member"); put("is_banned", true) }
    }

    @Test fun ownRoleAndProtectedTargetsAreCheckedBeforeRequests() {
        val admin = chat.community(42, 2, members)
        assertTrue(admin.manager)
        admin.members.filter { it.id in setOf(1L, 2L, 3L, 5L) }.forEach {
            assertTrue(admin.actions(it).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { admin.moderation(it, MemberAction.Ban, "") }
        }
        assertEquals(listOf(MemberAction.Unban), admin.actions(admin.members.last()))
        val owner = chat.community(42, 1, members)
        assertTrue(MemberAction.Demote in owner.actions(owner.members[1]))
        for (account in listOf(4L, 6L, 9L)) {
            val limited = chat.community(42, account, members)
            assertFalse(limited.manager)
            assertTrue(limited.actions(limited.members[3]).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { limited.update(limited.settings.copy(name = "Тест")) }
        }
    }

    @Test fun preventCrossChatOrAmbiguousRoles() {
        assertThrows(IllegalArgumentException::class.java) { chat.community(41, 1, members) }
        assertThrows(IllegalArgumentException::class.java) { chat.community(42, 1, JsonArray(members.toList() + members.toList())) }
        val topic = JsonObject(chat + ("topic_parent_id" to JsonPrimitive(3))).community(42, 1, members)
        assertTrue(topic.topic)
        assertFalse(topic.manager)
    }

    @Test fun onlyMuteUsesDurationAndModerationTargetsUserId() {
        val admin = chat.community(42, 2, members)
        val member = admin.members[3]
        val mute = admin.moderation(member, MemberAction.Mute, "  причина  ")
        assertEquals(42L, mute.getValue("chat_id").jsonPrimitive.long)
        assertEquals(4L, mute.getValue("user_id").jsonPrimitive.long)
        assertEquals("причина", mute.getValue("reason").jsonPrimitive.content)
        assertEquals(3600, mute.getValue("duration_seconds").jsonPrimitive.int)
        val ban = admin.moderation(member, MemberAction.Ban, "а".repeat(600))
        assertFalse("duration_seconds" in ban)
        assertEquals(512, ban.getValue("reason").jsonPrimitive.content.length)
    }

    @Test fun sendChangedFieldsOnlyAndPreservePrivateInvitation() {
        val owner = chat.community(42, 1, members)
        assertEquals("https://ni-os.ru/u/+ABC_2", owner.link)
        assertEquals(buildJsonObject {
            put("chat_id", 42)
            put("description", "")
            put("comments_enabled", true)
            put("auto_delete_seconds", 0)
        }, owner.update(owner.settings.copy(description = "", comments = true, autoDelete = 0)))
        assertThrows(IllegalArgumentException::class.java) { owner.update(owner.settings.copy(autoDelete = -1)) }
        val group = JsonObject(chat + ("chat_type" to JsonPrimitive("group"))).community(42, 1, members)
        assertFalse("comments_enabled" in group.update(group.settings.copy(name = "Тест", comments = true)))
    }
}
