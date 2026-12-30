package ru.nios.mess.notifications

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

@Serializable
data class PushSettings(
    val enabled: Boolean = false,
    val direct: Boolean = true,
    val groups: Boolean = true,
    val channels: Boolean = true,
    val activity: Boolean = true,
    val preview: Boolean = false,
    val sound: Boolean = true,
    val prompted: Boolean = false,
) {
    internal fun allows(kind: String?) = when (kind) {
        "private", "direct" -> direct
        "group" -> groups
        "channel" -> channels
        else -> direct || groups || channels
    }

    internal fun registration(token: String, locale: String, muted: Set<Long>) = buildJsonObject {
        put("fcm_token", token)
        put("platform", "android")
        put("notification_protocol", 2)
        put("notification_preferences", buildJsonObject {
            put("enabled", enabled)
            put("messages", allows(null))
            put("private", direct)
            put("groups", groups)
            put("channels", channels)
            put("activity", activity)
            put("calls", false)
            put("preview", preview)
            put("sound", sound)
            put("locale", locale)
            putJsonArray("muted_chat_ids") {
                muted.filter { it > 0 }.sorted().take(10_000).forEach { add(JsonPrimitive(it)) }
            }
        })
    }
}

enum class PushStatus { Disabled, LocalOnly, Waiting, Registering, Registered, Failed }

data class PushState(
    val owner: Long? = null,
    val settings: PushSettings = PushSettings(),
    val permitted: Boolean = false,
    val status: PushStatus = PushStatus.Disabled,
)

data class PushRoute(val chatId: Long, val messageId: Long?)

internal const val ROUTE_TTL = 24 * 60 * 60 * 1000L

internal fun messageKey(chatId: Long, messageId: Long) = "message:$chatId:$messageId"

internal class PushEvent(
    val owner: Long,
    val chatId: Long,
    val messageId: Long,
    val sender: Long?,
    val kind: String? = null,
    val secret: Boolean = false,
    val packet: String? = null,
    val replyId: Long? = null,
    val plainText: String? = null,
    val sound: Boolean = true,
    val activityId: String? = null,
    val created: Long = System.currentTimeMillis(),
    expiresAt: String? = null,
) {
    val key get() = activityId ?: messageKey(chatId, messageId)
    val read get() = messageId == 0L && activityId == null
    // Both transports use the same deadline. A malformed explicit expiry is never unlimited.
    val deadline = expiresAt?.let { it.timeMillis() ?: 0L }
    val expires = minOf(created + ROUTE_TTL, deadline ?: Long.MAX_VALUE)

    fun canPreview(settings: PushSettings, localSecret: Boolean?) =
        settings.enabled && settings.preview && !secret && localSecret == false &&
            activityId == null && !read && sender != null && sender != owner

    fun allowed(settings: PushSettings, localKind: String?, muted: Boolean, visible: Boolean): Boolean {
        if (owner <= 0 || !settings.enabled || sender == owner || muted || visible || read) return false
        if (activityId != null) return settings.activity
        return chatId > 0 && messageId > 0 && settings.allows(
            localKind?.takeIf { it in setOf("direct", "private", "group", "channel") } ?: kind,
        )
    }
}

private fun String.timeMillis(): Long? =
    runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(this).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()

internal fun parsePush(data: Map<String, String>, now: Long): PushEvent? {
    fun id(field: String) = data[field]?.toLongOrNull()?.takeIf { it > 0 }
    if (data["notification_protocol"] != "2") return null
    val owner = id("account_id") ?: return null
    val chat = id("chat_id")
    val created = data["created_at"]?.timeMillis() ?: return null
    if (created !in (now - ROUTE_TTL)..(now + 5 * 60_000L)) return null
    val sender = id("sender_id")
    val secret = data["is_secret"]?.lowercase() !in listOf(null, "false", "0")
    val expiresAt = data["expires_at"]
    return when (data["type"] ?: "new_message") {
        "chat_read" -> {
            if ("user_id" in data && id("user_id") != owner) return null
            PushEvent(owner, chat ?: return null, 0, owner, created = created, expiresAt = expiresAt)
        }
        "new_message", "message" -> PushEvent(
            owner, chat ?: return null, id("message_id") ?: return null, sender,
            kind = data["chat_kind"], secret = secret,
            packet = data["e2ee_content"].takeUnless { secret }, replyId = id("reply_to_id"),
            sound = data["notification_sound"] != "false", created = created, expiresAt = expiresAt,
        )
        "post_like", "post_comment" -> {
            val eventId = data["event_id"]?.takeIf { it.length in 1..160 } ?: return null
            PushEvent(owner, 0, 0, id("actor_id"), activityId = "activity:$eventId", created = created,
                sound = data["notification_sound"] != "false", expiresAt = expiresAt)
        }
        else -> null
    }?.takeIf { it.expires > now }
}
