package ru.nios.mess.core.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.BreakIterator
import java.util.Locale

private const val LOCATION = "nios:location:1:"
private const val INTERACTIVE = "nios-interactive-v1:"
private const val UNSUPPORTED = "Неподдерживаемое сообщение"
private val documentId = Regex("[A-Za-z0-9_-]{8,64}")
private val customEmoji = Regex(":[a-z0-9_]{2,64}:")

// Also recognize stripped invisible separators, truncated packets and future versions.
// The nios:// links used by the app are ordinary text.
private val packet = Regex("""nios:location:|nios-interactive-v\d+:|\u2063nios[-:]|nios:[\w-]+:v?\d+:""")

/** Call before persisting either the decrypted body or a plaintext preview. */
fun legacyDisplayText(text: String): String = legacyDisplayText(text, System.currentTimeMillis())

internal fun legacyDisplayText(text: String, nowMillis: Long): String {
    if ("nios" !in text) return text
    // Older builds could include an entire packet in a Markdown reply excerpt.
    if (text.startsWith("> ")) {
        val end = text.indexOf("\n\n")
        if (end > 0) {
            val excerpt = text.substring(0, end)
            if (excerpt.lineSequence().all { it.startsWith("> ") }) {
                val quote = when {
                    "nios:location:" in excerpt -> "> Геопозиция"
                    packet.containsMatchIn(excerpt) -> "> $UNSUPPORTED"
                    else -> excerpt
                }
                return quote + "\n\n" + displayBody(text.substring(end + 2), nowMillis)
            }
        }
    }
    return displayBody(text, nowMillis)
}

private fun displayBody(text: String, nowMillis: Long): String {
    val marker = packet.find(text) ?: return text
    val start = marker.range.first
    if (marker.value == "nios:location:") {
        if (text.length <= 2048 && text.startsWith(LOCATION, start)) {
            val data = parsePacket(text.substring(start + LOCATION.length))
            val expires = data?.literal("expires")?.toLongOrNull()
            if (data?.literal("active") == "false" || (expires != null && expires <= nowMillis)) {
                return "Передача завершена"
            }
        }
        return "Геопозиция"
    }
    val offset = if (text[start] == '\u2063') start + 1 else start
    if (text.length > 12_000 || !text.startsWith(INTERACTIVE, offset)) return UNSUPPORTED
    val data = parsePacket(text.substring(offset + INTERACTIVE.length)) ?: return UNSUPPORTED
    if (data.literal("v") != "1") return UNSUPPORTED
    val kind = data["kind"]?.stringValue()
    val label = when (kind) {
        "update" -> return "Служебное сообщение"
        "poll" -> "Опрос"
        "quiz" -> "Викторина"
        "list" -> "Общий список"
        else -> return UNSUPPORTED
    }
    // Rebuild only visible fields. The sender's free-form preview may contain another
    // packet, and the metadata includes private votes, answers and identifiers.
    if (!documentId.matches(data["document"]?.stringValue().orEmpty())) return UNSUPPORTED
    val title = data["title"]?.visibleText(180) ?: return UNSUPPORTED
    val items = data["items"] as? JsonArray ?: return UNSUPPORTED
    val count = if (kind == "list") 1..20 else 2..10
    if (items.size !in count) return UNSUPPORTED
    val options = items.map { it.visibleText(100) ?: return UNSUPPORTED }
    if (options.distinct().size != options.size) return UNSUPPORTED
    return buildString {
        append(label).append(": ").append(title)
        options.forEach { append("\n— ").append(it) }
    }
}

private fun JsonObject.literal(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content
private fun JsonElement.stringValue() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement.visibleText(limit: Int): String? {
    val value = stringValue()?.trim() ?: return null
    if (value.isEmpty() || '\u0000' in value || packet.containsMatchIn(value)) return null
    if (value.length <= limit) return value
    // Flutter counts graphemes and treats a custom emoji shortcode as one character.
    val characters = BreakIterator.getCharacterInstance(Locale.ROOT)
    characters.setText(customEmoji.replace(value, "\uFFFC"))
    return value.takeIf { characters.next(limit + 1) == BreakIterator.DONE }
}

private fun parsePacket(raw: String): JsonObject? {
    // Both Flutter schemas contain only a top-level object and flat arrays.
    // Bound nesting before passing untrusted data to a recursive decoder.
    var depth = 0
    var quoted = false
    var escaped = false
    for (char in raw) {
        when {
            escaped -> escaped = false
            quoted && char == '\\' -> escaped = true
            char == '"' -> quoted = !quoted
            quoted -> continue
            char == '[' || char == '{' -> if (++depth > 2) return null
            char == ']' || char == '}' -> if (--depth < 0) return null
        }
    }
    return try {
        Json.parseToJsonElement(raw) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }
}
