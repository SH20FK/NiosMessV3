package ru.nios.mess.core.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

fun messageAction(chatId: Long, messageId: Long, emoji: String? = null) = buildJsonObject {
    put("chat_id", chatId)
    put("message_id", messageId)
    if (emoji != null) put("emoji", emoji)
}

/** The server sends a delta to the actor and other participants. Older gateways sent a snapshot. */
sealed interface ReactionUpdate {
    fun applyTo(counts: Map<String, Int>): Map<String, Int>

    data class Snapshot(val counts: Map<String, Int>) : ReactionUpdate {
        override fun applyTo(counts: Map<String, Int>) = this.counts
    }

    data class Change(val emoji: String, val added: Boolean) : ReactionUpdate {
        override fun applyTo(counts: Map<String, Int>): Map<String, Int> {
            val next = (counts[emoji] ?: 0) + if (added) 1 else -1
            return if (next > 0) counts + (emoji to next) else counts - emoji
        }
    }

    companion object {
        fun parse(payload: JsonObject): ReactionUpdate? {
            val all = payload["reactions"] as? JsonObject
            if (all != null) return Snapshot(all.mapValues { (_, v) ->
                (v as? JsonPrimitive)?.intOrNull ?: 0
            }.filterValues { it > 0 })
            val emoji = (payload["emoji"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: return null
            return when ((payload["action"] as? JsonPrimitive)?.contentOrNull) {
                "added" -> Change(emoji, true)
                "removed" -> Change(emoji, false)
                else -> null
            }
        }
    }
}
