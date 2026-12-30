package ru.nios.mess.core.data

import kotlinx.serialization.json.*
import java.time.Instant
import java.util.UUID

/** Reuse the exact envelope on ambiguous responses, even with randomized encryption. */
class ScheduleAttempt(val owner: Long, val chatId: Long, val due: Instant) {
    private val id = UUID.randomUUID().toString()
    private var sent: JsonObject? = null
    internal suspend fun request(body: suspend () -> JsonObject): JsonObject {
        sent?.let { return it }
        val payload = body()
        check(payload["chat_id"]?.jsonPrimitive?.longOrNull == chatId)
        return buildJsonObject {
            put("id", id)
            put("due_at", due.toString())
            put("kind", "message")
            put("payload", payload)
        }.also { sent = it }
    }
}

class ScheduledItem internal constructor(val owner: Long, val id: String, val due: Instant, val label: String, val failed: Boolean) {
    internal companion object {
        fun parse(source: JsonObject, chat: Long, owner: Long): ScheduledItem? = runCatching {
            require(source.getValue("chat_id").jsonPrimitive.long == chat)
            val id = UUID.fromString(source.getValue("id").jsonPrimitive.content).toString()
            val due = Instant.parse(source.getValue("due_at").jsonPrimitive.content)
            val content = (source["payload"] as? JsonObject)?.get("content")?.jsonPrimitive?.contentOrNull
            val label = when {
                source["kind"]?.jsonPrimitive?.contentOrNull == "reminder" -> "Напоминание"
                !content.isNullOrBlank() -> legacyDisplayText(content).take(180)
                else -> "Зашифрованное сообщение"
            }
            ScheduledItem(owner, id, due, label, source.getValue("state").jsonPrimitive.content == "failed")
        }.getOrNull()
    }
}
