package ru.nios.mess.ui.chats

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import ru.nios.mess.core.data.ChatEntity
import java.time.Instant

class PostingAccessTest {
    private val group = ChatEntity(8, false, "group", "Группа", null, null, "", null,
        0, 0, 2, false, false, null, false, true, false, null)

    private fun row(role: String, id: Long = 7, muted: Boolean = false, banned: Boolean = false,
                    until: String? = null) = buildJsonObject {
        put("user_id", id)
        put("role", role)
        put("is_muted", muted)
        put("is_banned", banned)
        if (until != null) put("muted_until", until)
    }

    @Test fun personalAndSavedChatsNeverRequestMembership() = runBlocking {
        val direct = group.copy(chatType = "direct")
        for (chat in listOf(direct, direct.copy(isSaved = true))) {
            assertEquals(PostingStatus.Allowed, resolvePostingAccess(chat, 7) { _, _ -> error("unexpected request") })
        }
        assertEquals(PostingStatus.NoAccess,
            resolvePostingAccess(direct.copy(isSecret = true), 7) { _, _ -> error("unexpected request") })
    }

    @Test fun onlyOwnerAndAdminMayPublishToChannel() = runBlocking {
        for ((role, expected) in mapOf("member" to PostingStatus.Subscriber, "owner" to PostingStatus.Allowed,
            "ADMIN" to PostingStatus.Allowed, "unknown" to PostingStatus.Failed)) {
            val result = resolvePostingAccess(group.copy(chatType = "channel"), 7) { action, data ->
                assertEquals("get_members", action)
                assertEquals(JsonPrimitive(8L), data["chat_id"])
                JsonArray(listOf(row("owner", 22), row(role)))
            }
            assertEquals(expected, result)
        }
    }

    @Test fun moderationOverridesRoleAndMuteExpiryIsRespected() {
        val now = Instant.parse("2026-03-08T10:00:00Z")
        fun access(row: JsonObject) = postingRole(JsonArray(listOf(row)), 7, channel = false, now = now)
        assertEquals(PostingStatus.NoAccess, access(row("owner", banned = true)))
        assertEquals(PostingStatus.Muted, access(row("admin", muted = true)))
        assertEquals(PostingStatus.Muted, access(row("member", muted = true, until = "bad date")))
        assertEquals(PostingStatus.Muted, access(row("member", muted = true, until = "2026-03-08T10:00:01Z")))
        assertEquals(PostingStatus.Allowed, access(row("member", muted = true, until = "2026-03-08T10:00:00Z")))
        assertEquals(PostingStatus.Allowed, access(row("member", muted = true, until = "2026-03-07T10:00:00")))
    }

    @Test fun noMembershipOrAmbiguousRowsNeverGrantPermission() {
        val admin = row("admin")
        assertEquals(PostingStatus.NoAccess, postingRole(JsonArray(listOf(row("owner", 99))), 7, false))
        assertEquals(PostingStatus.Failed, postingRole(JsonArray(listOf(admin, row("member"))), 7, true))
        assertEquals(PostingStatus.Failed, postingRole(JsonArray(listOf(JsonObject(admin - "is_muted"))), 7, true))
    }

    @Test fun topicStateIsCheckedBeforePostingAndInboxMuteIsIrrelevant() = runBlocking {
        for (closed in listOf(false, true)) {
            val requests = mutableListOf<String>()
            val result = resolvePostingAccess(group, 7) { action, payload ->
                requests.add(action)
                assertEquals(JsonPrimitive(group.id), payload["chat_id"])
                if (action == "get_chat") buildJsonObject {
                    put("id", group.id)
                    put("chat_type", "group")
                    put("topic_parent_id", 9)
                    put("topic_closed", closed)
                } else JsonArray(listOf(row("member")))
            }
            assertEquals(if (closed) PostingStatus.Closed else PostingStatus.Allowed, result)
            assertEquals(if (closed) listOf("get_chat") else listOf("get_chat", "get_members"), requests)
        }
    }

    @Test fun latePermissionDoesNotOverrideRevocationOrDisconnect() = runBlocking {
        val first = CompletableDeferred<PostingStatus>()
        var calls = 0
        val access = PostingAccess(PostingStatus.Allowed) {
            if (++calls == 1) first.await() else PostingStatus.NoAccess
        }
        val oldCheck = async(start = CoroutineStart.UNDISPATCHED) { access.verify() }
        assertFalse(access.verify())
        first.complete(PostingStatus.Allowed)
        assertFalse(oldCheck.await())
        assertEquals(PostingStatus.NoAccess, access.status)
        access.offline()
        assertFalse(access.allowed)
    }
}
