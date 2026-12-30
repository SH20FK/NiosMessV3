package ru.nios.mess.ui.chats

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.core.data.MessageEntity

class MessageTextActionsTest {
    private val message = MessageEntity(10, 7, 42, "Алёна", "text", "> Когда?\n\nЗавтра", false,
        false, 9, null, "{}", false, null, null)
    private val direct = ChatEntity(8, false, "direct", "Игорь", null, null, "", null,
        0, 0, 2, false, false, null, false, false, false, 82)

    @Test fun onlyAvailablePlainOrDecryptedTextCanBeReused() {
        assertTrue(message.hasActionableText())
        assertTrue(message.copy(isE2ee = true, e2eeDecrypted = true).hasActionableText())
        listOf(
            message.copy(isE2ee = true, text = "Зашифровано ключом другой сессии"),
            message.copy(isDeleted = true),
            message.copy(id = 0),
            message.copy(text = " \n "),
            message.copy(msgType = "call_log"),
            message.copy(msgType = "legacy"),
            message.copy(msgType = "media"),
            message.copy(mediaUrl = "photo"),
            message.copy(attachment = "{}"),
            message.copy(text = "Опрос\n\u2063nios-interactive-v1:{}"),
        ).forEach { assertFalse(it.hasActionableText()) }
    }

    @Test fun onlyOtherOrdinaryDirectChatsAndGroupsCanReceiveAForward() {
        assertTrue(direct.canReceiveForward(message.chatId))
        assertTrue(direct.copy(chatType = "group").canReceiveForward(message.chatId))
        listOf(
            direct.copy(id = 0),
            direct.copy(id = message.chatId),
            direct.copy(isSecret = true),
            direct.copy(isSaved = true),
            direct.copy(chatType = "channel"),
            direct.copy(chatType = "unknown"),
        ).forEach { assertFalse(it.canReceiveForward(message.chatId)) }
    }
}
