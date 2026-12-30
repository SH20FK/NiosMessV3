package ru.nios.mess.ui.groups

import kotlinx.serialization.json.*
import java.net.URI

private val publicCode = Regex("""[\p{L}\p{N}_-]{1,64}""")
private val privateCode = Regex("""\+[A-Za-z0-9_-]{1,64}""")
private val linkPath = Regex("""/(?:u|join|c)/([^/]+)/?""")

internal fun conversationCode(input: String): String? {
    val value = input.trim()
    if (value.length !in 1..1024) return null
    val code = if ('/' in value) {
        val url = when {
            value.startsWith("ni-os.ru/", ignoreCase = true) -> "https://$value"
            value.startsWith("/") && !value.startsWith("//") -> "https://ni-os.ru$value"
            else -> value
        }
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val trusted = when (uri.scheme?.lowercase()) {
            "https" -> uri.rawAuthority?.lowercase() in setOf("ni-os.ru", "www.ni-os.ru")
            "niosmess" -> uri.rawAuthority == "w"
            else -> false
        }
        if (!trusted || uri.rawQuery != null || uri.rawFragment != null) return null
        // URI.path decodes once without converting the leading '+' into a space.
        if (!linkPath.matches(uri.rawPath)) return null
        linkPath.matchEntire(uri.path)?.groupValues?.get(1) ?: return null
    } else if (value.startsWith('@') && publicCode.matches(value.drop(1))) value.drop(1) else value
    return when {
        privateCode.matches(code) -> code
        publicCode.matches(code) -> code
        else -> null
    }
}

internal fun invitePayload(code: String): JsonObject = buildJsonObject {
    require(privateCode.matches(code) || publicCode.matches(code))
    put("slug", code)
    if (code.startsWith('+')) put("invite_token", code.drop(1))
}

internal data class ConversationDetails(
    val name: String = "",
    val description: String = "",
    val username: String = "",
    val privateChat: Boolean = false,
    val comments: Boolean = true,
) {
    val slug get() = username.trim().removePrefix("@")
    val validSlug get() = slug.matches(Regex("[A-Za-z0-9_-]{3,32}"))

    fun valid(channel: Boolean) = name.trim().length in 2..64 && description.length <= 255 &&
        (!channel || privateChat || validSlug)

    fun payload(channel: Boolean, members: Collection<Long>): JsonObject = buildJsonObject {
        require(valid(channel))
        put("name", name.trim())
        put("chat_type", if (channel) "channel" else "group")
        put("is_private", privateChat)
        if (description.isNotBlank()) put("description", description.trim())
        if (channel) {
            if (!privateChat) put("username", slug)
            put("comments_enabled", comments)
        } else {
            require(members.isNotEmpty() && members.all { it > 0 })
            putJsonArray("member_user_ids") { members.distinct().forEach { add(it) } }
        }
    }
}

internal fun JsonObject.failedInvitations(selected: Set<Long>): Set<Long> =
    (this["failed_user_ids"] as? JsonArray).orEmpty().mapNotNullTo(linkedSetOf()) {
        (it as? JsonPrimitive)?.longOrNull?.takeIf(selected::contains)
    }

internal data class InvitePreview(
    val code: String,
    val name: String,
    val channel: Boolean,
    val description: String?,
    val avatar: String?,
    val members: Int?,
)

internal fun JsonObject.preview(code: String): InvitePreview {
    fun field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val type = field("chat_type")
    require(type == "group" || type == "channel")
    require(field("is_private")?.toBooleanStrictOrNull() == code.startsWith('+'))
    return InvitePreview(
        code, requireNotNull(field("name")), type == "channel", field("description"),
        field("avatar_url"), field("members_count")?.toIntOrNull()?.takeIf { it >= 0 },
    )
}
