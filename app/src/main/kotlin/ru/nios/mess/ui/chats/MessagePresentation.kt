package ru.nios.mess.ui.chats

import ru.nios.mess.core.data.MessageEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

// SQLite responses may omit the UTC suffix. Never interpret a server time as local.
private val serverTime = DateTimeFormatter.ISO_DATE_TIME.withZone(ZoneOffset.UTC)
private val shortTime = DateTimeFormatter.ofPattern("HH:mm")

internal fun messageInstant(value: String?): Instant? {
    if (value.isNullOrBlank()) return null
    return try {
        val iso = if (value.getOrNull(10) == ' ') value.replaceRange(10, 11, "T") else value
        serverTime.parse(iso, Instant::from)
    } catch (_: DateTimeParseException) {
        null
    }
}

internal fun formatShortTime(iso: String?): String =
    messageInstant(iso)?.atZone(ZoneId.systemDefault())?.format(shortTime).orEmpty()

internal data class MessageTime(val instant: Instant?, val day: LocalDate?, val label: String)

/** Adjacent lazy rows share their neighbours' timestamps. Retain only a small window. */
internal class MessageTimes(private val zone: ZoneId) {
    private val missing = MessageTime(null, null, "")
    private val times = object : LinkedHashMap<String, MessageTime>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MessageTime>) = size > 128
    }

    operator fun get(iso: String?): MessageTime {
        if (iso == null) return missing
        return times.getOrPut(iso) {
            val instant = messageInstant(iso) ?: return@getOrPut missing
            val local = instant.atZone(zone)
            MessageTime(instant, local.toLocalDate(), local.format(shortTime))
        }
    }
}

internal fun consecutive(
    a: MessageEntity,
    b: MessageEntity?,
    first: Instant? = messageInstant(a.sentAt),
    second: Instant? = messageInstant(b?.sentAt),
): Boolean {
    if (b == null || a.senderId != b.senderId || a.chatId != b.chatId) return false
    if (first == null || second == null) return false
    return kotlin.math.abs(first.epochSecond - second.epochSecond) <= 300
}

internal fun MessageEntity.author(ownId: Long?, fallback: String = "Собеседник"): String =
    if (ownId == senderId) "Вы" else senderDisplayName.ifBlank { fallback }

internal fun MessageEntity.snippet(): String = when {
    isDeleted -> "Сообщение удалено"
    text.isNotBlank() -> text
    msgType == "voice" -> "Голосовое сообщение"
    msgType == "sticker" -> "Стикер"
    msgType == "circle" -> "Видеосообщение"
    msgType == "call_log" -> "Звонок"
    else -> "Вложение"
}

internal const val MAX_QUOTE = 300

// Plain Markdown keeps selected text readable in older Nios clients. The actual
// relationship is always the server's reply_to_id, never a sender supplied in text.
internal fun withExcerpt(body: String, excerpt: String?): String =
    if (excerpt.isNullOrBlank()) body
    else excerpt.trim().lines().joinToString("\n") { "> $it" } + "\n\n" + body

internal data class ReplyContent(val body: String, val excerpt: String? = null)

internal fun splitReply(text: String, source: MessageEntity?): ReplyContent {
    val plain = ReplyContent(text)
    if (source == null || source.isDeleted || !text.startsWith("> ")) return plain
    val end = text.indexOf("\n\n")
    if (end !in 3..(MAX_QUOTE * 3) || end + 2 >= text.length) return plain
    val lines = text.substring(0, end).lines()
    if (lines.any { !it.startsWith("> ") }) return plain
    val quote = lines.joinToString("\n") { it.drop(2) }
    if (quote.isBlank() || quote.length > MAX_QUOTE || !source.text.replace("\r\n", "\n").contains(quote)) return plain
    return ReplyContent(text.substring(end + 2), quote)
}

private val profileLink = Regex("""https://ni-os[.]ru/u/([A-Za-z0-9_]{1,64})/?""", RegexOption.IGNORE_CASE)

internal fun searchTerm(input: String): String {
    val value = input.trim()
    return profileLink.matchEntire(value)?.groupValues?.get(1) ?: value.removePrefix("@")
}
