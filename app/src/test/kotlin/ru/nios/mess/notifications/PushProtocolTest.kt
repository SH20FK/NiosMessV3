package ru.nios.mess.notifications

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PushProtocolTest {
    private val now = Instant.parse("2026-03-20T12:00:00Z").toEpochMilli()
    private val data = mapOf(
        "notification_protocol" to "2", "account_id" to "7", "chat_id" to "42",
        "message_id" to "27", "sender_id" to "8", "created_at" to "2026-03-20T12:00:00",
        "body" to "must never be used", "chat_kind" to "group",
    )

    @Test fun registrationUsesDataProtocolAndMutedIds() {
        val settings = PushSettings(enabled = true, direct = false, groups = false, channels = false)
        val payload = settings.registration("token", "ru", setOf(-1L, 7L, 1L))
        val options = payload.getValue("notification_preferences").jsonObject
        assertEquals("2", payload["notification_protocol"].toString())
        assertEquals("[1,7]", options.getValue("muted_chat_ids").jsonArray.toString())
        assertEquals("false", options["messages"].toString())
        assertEquals("false", options["preview"].toString())
    }

    @Test fun rejectsUnknownAccountWrongProtocolAndExpiredEvents() {
        assertNull(parsePush(data - "account_id", now))
        assertNull(parsePush(data + ("account_id" to "0"), now))
        assertNull(parsePush(data + ("notification_protocol" to "1"), now))
        assertNull(parsePush(data + ("expires_at" to "2026-03-20T12:00:00+00:00"), now))
        assertNull(parsePush(data, now + ROUTE_TTL + 1))
    }

    @Test fun sameMessageHasOneKeyAcrossTransportsAndNoServerPreview() {
        val remote = parsePush(data + ("event_id" to "untrusted"), now)!!
        assertEquals(PushEvent(7, 42, 27, 8).key, remote.key)
        assertNull(remote.plainText)
        assertTrue(parsePush(data + ("is_secret" to "true") - "sender_id", now)!!.secret)
    }

    @Test fun filtersUseLocalChatWhenKnownAndSuppressMutedVisibleAndOwn() {
        val enabled = PushSettings(enabled = true, groups = false)
        val remote = parsePush(data, now)!!
        assertFalse(remote.allowed(enabled, null, false, false))
        assertTrue(remote.allowed(enabled, "direct", false, false))
        assertFalse(remote.allowed(enabled, "direct", true, false))
        assertFalse(remote.allowed(enabled, "direct", false, true))
        assertFalse(PushEvent(7, 42, 27, 7).allowed(enabled, "direct", false, false))
        assertTrue(PushEvent(7, 42, 27, 8).allowed(enabled, "unknown", false, false))
        assertFalse(PushEvent(7, 42, 27, 8).allowed(PushSettings(), "direct", false, false))
    }

    @Test fun readsRequireOwnAccountAndNoMessageId() {
        val receipt = (data - "message_id") + ("type" to "chat_read")
        assertTrue(parsePush(receipt, now)!!.read)
        assertNull(parsePush(receipt + ("user_id" to "8"), now))
    }

    @Test fun onlyOriginalOwnerAndNonceBeforeExpiryMayOpenChat() {
        val tap = Tap("original", 7, 42, 27, now + 1)
        assertNull(tap.route("original", 8, now))
        assertNull(tap.route("forged", 7, now))
        assertNull(tap.route("original", 7, now + 1))
        assertEquals(PushRoute(42, 27), tap.route("original", 7, now))
    }

    @Test fun enabledPreviewsStillRequireKnownOrdinaryChatOnBothTransports() {
        val settings = PushSettings(enabled = true, preview = true)
        val event = parsePush(data + ("is_secret" to "true") + ("e2ee_content" to "packet"), now)!!
        assertNull(event.packet)
        assertNull(event.plainText)
        assertFalse(event.canPreview(settings, localSecret = false))
        assertTrue(previewLines(listOf(PreviewLine(1, "prior", now + 100)), event, "private", now).isEmpty())
        val ws = PushEvent(7, 42, 27, 8, plainText = "text")
        assertFalse(ws.canPreview(settings, localSecret = true))
        assertFalse(ws.canPreview(settings, localSecret = null))
        assertFalse(ws.canPreview(settings.copy(preview = false), localSecret = false))
        assertTrue(ws.canPreview(settings, localSecret = false))
    }

    @Test fun earliestDeadlineBoundsGroupedPreviewAndRoute() {
        val short = parsePush(data + ("expires_at" to "2026-03-20T12:00:02Z"), now)!!
        val ordinary = PushEvent(7, 42, 28, 8, created = now)
        val lines = previewLines(emptyList(), short, "short", now)
        val grouped = previewLines(lines, ordinary, "ordinary", now + 1)
        val expires = grouped.minOf { it.expires }
        assertEquals(now + 2_000, expires)
        assertNull(Tap("nonce", 7, 42, 28, expires, now).route("nonce", 7, expires))
        assertEquals(listOf(28L), previewLines(lines, ordinary, "ordinary", expires).map { it.message })
        assertTrue(previewLines(emptyList(), short, "short", expires).isEmpty())
        assertNull(parsePush(data + ("expires_at" to "invalid"), now))
        assertEquals(now + ROUTE_TTL, parsePush(data + ("expires_at" to "2027-03-20T12:00:02Z"), now)!!.expires)
    }

    @Test fun duplicateOnlyShortensItsOwnCardWhenServerSpecifiesExpiry() {
        val shown = Tap("nonce", 7, 42, 28, now + ROUTE_TTL, now, listOf(27, 28))
        val late = PushEvent(7, 42, 27, 8, created = now - 1, expiresAt = "2026-03-20T12:00:03")
        assertEquals(now + 3_000, shown.earlierDeadline(late))
        assertNull(shown.copy(owner = 8).earlierDeadline(late))
        assertNull(shown.copy(chat = 43).earlierDeadline(late))
        assertNull(shown.copy(messages = listOf(28)).earlierDeadline(late))
        assertNull(shown.earlierDeadline(PushEvent(7, 42, 27, 8, created = now - 1)))
    }

    @Test fun delayedOriginalMatchesEditedOrDeletedIdOnlyInItsOwnAccountAndChat() {
        val late = parsePush(data + ("event_id" to "different"), now)!!
        val discarded = discardKey(7, 42, 27)
        assertEquals(discarded, discardKey(late.owner, late.chatId, late.messageId))
        assertFalse(discarded == discardKey(8, 42, 27))
        assertFalse(discarded == discardKey(7, 43, 27))
        assertFalse(discarded == discardKey(7, 42, 28))
    }
}
