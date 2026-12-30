package ru.nios.mess.ui.groups

import kotlinx.serialization.json.*

internal data class CommunityMember(
    val id: Long,
    val name: String,
    val username: String?,
    val avatar: String?,
    val role: String,
    val muted: Boolean,
    val banned: Boolean,
) {
    val label get() = when (role) {
        "owner" -> "Владелец"
        "admin" -> "Администратор"
        "member" -> "Участник"
        else -> "Роль неизвестна"
    }
}

internal enum class MemberAction(val title: String, val method: String) {
    Promote("Назначить администратором", "promote_member"),
    Demote("Снять права администратора", "promote_member"),
    Mute("Запретить писать на час", "mute_member"),
    Unmute("Разрешить писать", "mute_member"),
    Ban("Заблокировать", "ban_member"),
    Unban("Снять блокировку", "ban_member"),
}

internal data class CommunitySettings(
    val name: String,
    val description: String,
    val comments: Boolean?,
    val autoDelete: Int,
) {
    val valid get() = name.trim().length in 2..64 && description.length <= 255 && autoDelete in 0..31536000
}

internal data class CommunityProfile(
    val id: Long,
    val settings: CommunitySettings,
    val avatar: String?,
    val channel: Boolean,
    val privateChat: Boolean?,
    val link: String?,
    val topic: Boolean,
    val members: List<CommunityMember>,
    val me: CommunityMember?,
) {
    val manager get() = !topic && me != null && !me.banned && (me.role == "owner" || me.role == "admin")

    fun actions(target: CommunityMember): List<MemberAction> {
        if (!manager || target.id == me?.id || target.role !in listOf("admin", "member") ||
            target.username?.lowercase() in listOf("support", "supportbot")) return emptyList()
        if (target.role == "admin" && me?.role != "owner") return emptyList()
        if (target.banned) return listOf(MemberAction.Unban)
        return listOf(
            if (target.role == "admin") MemberAction.Demote else MemberAction.Promote,
            if (target.muted) MemberAction.Unmute else MemberAction.Mute,
            MemberAction.Ban,
        )
    }

    fun moderation(target: CommunityMember, action: MemberAction, reason: String) = buildJsonObject {
        require(target in members && action in actions(target))
        put("chat_id", id)
        put("user_id", target.id)
        when (action) {
            MemberAction.Promote, MemberAction.Demote -> put("role", if (action == MemberAction.Promote) "admin" else "member")
            MemberAction.Mute, MemberAction.Unmute -> {
                put("mute", action == MemberAction.Mute)
                if (action == MemberAction.Mute) put("duration_seconds", 3600)
            }
            MemberAction.Ban, MemberAction.Unban -> put("ban", action == MemberAction.Ban)
        }
        if (reason.isNotBlank() && (action == MemberAction.Ban || action == MemberAction.Mute)) {
            put("reason", reason.trim().take(512))
        }
    }

    fun update(next: CommunitySettings) = buildJsonObject {
        require(manager && next.valid)
        put("chat_id", id)
        if (next.name != settings.name) put("name", next.name.trim())
        if (next.description != settings.description) put("description", next.description.trim())
        if (channel && next.comments != null && next.comments != settings.comments) put("comments_enabled", next.comments)
        if (next.autoDelete != settings.autoDelete) put("auto_delete_seconds", next.autoDelete)
    }
}

private fun JsonObject.field(key: String) =
    (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

internal fun JsonObject.community(id: Long, account: Long, rows: JsonArray): CommunityProfile {
    require(id > 0 && field("id")?.toLongOrNull() == id && field("chat_type") in listOf("group", "channel"))
    require(field("is_saved") != "true")
    val members = rows.map {
        val row = it.jsonObject
        val memberId = requireNotNull(row.field("user_id")?.toLongOrNull()?.takeIf { value -> value > 0 })
        val username = row.field("username")?.removePrefix("@")
        CommunityMember(
            memberId, row.field("display_name") ?: username ?: "Пользователь №$memberId",
            username, row.field("avatar_url"), row.field("role")?.lowercase().orEmpty(),
            row.field("is_muted") == "true", row.field("is_banned") == "true",
        )
    }
    require(members.distinctBy { it.id }.size == members.size)
    val channel = field("chat_type") == "channel"
    val privateChat = field("is_private")?.toBooleanStrictOrNull()
    val link = listOfNotNull(field("share_link"), field("invite_link")).firstNotNullOfOrNull { url ->
        conversationCode(url)?.takeIf { it.startsWith('+') == privateChat }?.let { "https://ni-os.ru/u/$it" }
    }
    return CommunityProfile(
        id, CommunitySettings(
            requireNotNull(field("name")), field("description").orEmpty(),
            field("comments_enabled")?.toBooleanStrictOrNull()?.takeIf { channel },
            field("auto_delete_seconds")?.toIntOrNull() ?: 0,
        ),
        field("avatar_url"), channel, privateChat, link, field("topic_parent_id") != null,
        members, members.find { it.id == account },
    )
}
