package ru.nios.mess.ui.chats

import org.junit.Assert.*
import org.junit.Test

class ChatLinkTest {
    @Test fun resolvesOnlyKnownTargets() {
        assertEquals(ChatLink.Message(12, 42), parseChatLink("https://ni-os.ru/chat/12?highlightMessageId=42"))
        assertEquals(ChatLink.Message(12, 42), parseChatLink("niosmess://w/chat/12/42"))
        assertEquals(ChatLink.Invite("+abc"), parseChatLink("https://ni-os.ru/u/+abc"))
        assertEquals("eva.name", searchTerm("https://ni-os.ru/u/@eva.name?from=test"))
    }
    @Test fun rejectsAmbiguousAndOffDomainLinks() {
        listOf("https://ni-os.ru.evil.org/u/eva", "https://someone@ni-os.ru/chat/12",
            "https://ni-os.ru/u/../", "https://ni-os.ru/u/eva%2Ffoo", "http://ni-os.ru/chat/12",
            "niosmess://unknown/chat/1", "niosmess://w/chat/0", "niosmess://w/chat/-1",
            "https://ni-os.ru/chat/12?message_id=1&message_id=2", "https://ni-os.ru/chat/12/14?message_id=13"
        ).forEach { assertNull(it, parseChatLink(it)) }
    }
}
