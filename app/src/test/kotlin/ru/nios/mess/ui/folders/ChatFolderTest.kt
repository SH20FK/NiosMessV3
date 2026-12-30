package ru.nios.mess.ui.folders

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import ru.nios.mess.core.data.ChatEntity

class ChatFolderTest {
    private val chat = ChatEntity(
        id = 100L, name = "Работа", chatType = "group", isSaved = false, username = null,
        avatarUrl = null, lastMessagePreview = "", lastMessageTimestamp = 0, lastMessageTime = null,
        unreadCount = 0, membersCount = 2, isSecret = false, isPinned = false, pinnedAt = null,
        isArchived = false, notificationsMuted = false, isOnline = false, partnerUserId = null,
    )

    @Test fun combinesTypesAndManualChatsBeforeApplyingUnread() {
        val folder = ChatFolder(ids = setOf(7L), types = setOf("group"), unread = true)
        assertFalse(folder.matches(chat))
        assertTrue(folder.matches(chat.copy(markedUnread = true)))
        assertTrue(folder.matches(chat.copy(id = 7L, chatType = "direct", unreadCount = 1)))
        assertFalse(folder.matches(chat.copy(id = 7L, chatType = "direct")))
        assertFalse(folder.matches(chat.copy(id = 8L, chatType = "direct", unreadCount = 1)))
    }

    @Test fun editingPreservesUnknownIdsVersionAndRules() {
        val input = Json.parseToJsonElement("""
            {"folders":[{"id":"01185ea1-7f6a-4f4e-9af7-30ee6eb845bf","version":72,"position":4,
              "title":"Тест","rules":{"chat_ids":[9,9223372036854775807],"types":["direct"],
              "unread_only":true,"future":{"custom":true}}}]}
        """).jsonObject
        val edited = parseFolders(input).single().toggle(9L).toggle(11L).copy(title = " Новое ")
        val result = edited.payload()
        val rules = result.getValue("rules").jsonObject
        assertEquals(72L, result.getValue("version").jsonPrimitive.long)
        assertEquals(4, result.getValue("position").jsonPrimitive.int)
        assertEquals("Новое", result.getValue("title").jsonPrimitive.content)
        assertEquals(setOf(Long.MAX_VALUE, 11L), rules.getValue("chat_ids").jsonArray.map { it.jsonPrimitive.long }.toSet())
        assertEquals(edited.rules["future"], rules["future"])
        assertEquals(edited.rules["types"], rules["types"])
        assertEquals(edited.rules["unread_only"], rules["unread_only"])
    }

    @Test fun boundsManualSelectionAndChecksTitle() {
        val full = ChatFolder(title = "😀".repeat(40), ids = (1L..500L).toSet())
        assertTrue(full.valid)
        assertEquals(full, full.toggle(501L))
        assertTrue(501L in full.toggle(1L).toggle(501L).ids)
        assertFalse(full.copy(title = " ").valid)
        assertFalse(full.copy(title = "я".repeat(41)).valid)
        assertFalse(full.copy(ids = emptySet()).valid)
    }

    @Test fun malformedResponseDoesNotMasqueradeAsEmptyFolderList() {
        assertTrue(runCatching { parseFolders(JsonObject(emptyMap())) }.isFailure)
        assertTrue(parseFolders(buildJsonObject { putJsonArray("folders") {} }).isEmpty())
    }
}
