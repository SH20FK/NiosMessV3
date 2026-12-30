package ru.nios.mess.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class WsRequestEnvelope(
    val action: String,
    val payload: JsonObject = JsonObject(emptyMap()),
    @SerialName("request_id") val requestId: String? = null,
    val token: String? = null,
    @SerialName("message_id") val messageId: String? = null,
)

@Serializable
data class WsUserSummaryDto(
    val id: Long,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    val bio: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("is_online") val isOnline: Boolean = false,
    @SerialName("is_bot") val isBot: Boolean = false,
    val email: String? = null,
    @SerialName("is_pending_deletion") val pendingDeletion: Boolean = false,
    @SerialName("deletion_scheduled_at") val deletionAt: String? = null,
    @SerialName("two_fa_enabled") val twoFaEnabled: Boolean = false,
    @SerialName("public_key") val publicKey: String? = null,
)

@Serializable
data class WsMessageDto(
    val id: Long,
    @SerialName("client_message_id") val clientMessageId: String? = null,
    @SerialName("chat_id") val chatId: Long,
    @SerialName("sender_id") val senderId: Long,
    @SerialName("sender_username") val senderUsername: String = "",
    @SerialName("sender_display_name") val senderDisplayName: String = "",
    @SerialName("sender_avatar_url") val senderAvatarUrl: String? = null,
    @SerialName("msg_type") val msgType: String = "text",
    val content: String? = null,
    @SerialName("is_e2ee") val isE2ee: Boolean = false,
    @SerialName("e2ee_content") val e2eeContent: String? = null,
    @SerialName("reply_to_id") val replyToId: Long? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_name") val mediaName: String? = null,
    val reactions: Map<String, Int> = emptyMap(),
    @SerialName("is_deleted") val isDeleted: Boolean = false,
    @SerialName("sent_at") val sentAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val sticker: JsonElement? = null,
    @SerialName("edited_at") val editedAt: String? = null,
)

@Serializable
data class WsChatDto(
    val id: Long,
    @SerialName("is_saved") val isSaved: Boolean = false,
    @SerialName("chat_type") val chatType: String = "direct",
    val name: String = "",
    val username: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("last_message") val lastMessage: WsMessageDto? = null,
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("marked_unread") val markedUnread: Boolean = false,
    @SerialName("members_count") val membersCount: Int = 0,
    @SerialName("is_secret") val isSecret: Boolean = false,
    @SerialName("is_pinned") val isPinned: Boolean = false,
    @SerialName("pinned_at") val pinnedAt: String? = null,
    @SerialName("is_archived") val isArchived: Boolean = false,
    @SerialName("notifications_muted") val notificationsMuted: Boolean = false,
    @SerialName("is_online") val isOnline: Boolean = false,
    @SerialName("with_user_id") val withUserId: Long? = null,
    @SerialName("partner_user_id") val partnerUserId: Long? = null,
    @SerialName("with_user") val withUser: WsUserSummaryDto? = null,
)

@Serializable
data class PrivacyRuleDto(
    val key: String,
    @SerialName("default_policy") val policy: String,
    @SerialName("always_allow") val alwaysAllow: List<Long> = emptyList(),
    @SerialName("never_allow") val neverAllow: List<Long> = emptyList(),
) {
    // Editing a default must preserve the account's existing exceptions.
    fun changeRequest(revision: Long): JsonObject = buildJsonObject {
        put("key", key)
        put("default_policy", policy)
        putJsonArray("always_allow") { alwaysAllow.forEach { add(it) } }
        putJsonArray("never_allow") { neverAllow.forEach { add(it) } }
        if (revision > 0) put("expected_revision", revision)
    }
}

@Serializable
data class PrivacySettingsDto(
    val rules: List<PrivacyRuleDto>,
    val revision: Long = 0,
)

@Serializable
data class WsSessionItemDto(
    val id: Long,
    @SerialName("device_info") val deviceInfo: String? = null,
    @SerialName("ip_address") val ipAddress: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_active") val lastActive: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = false,
) {
    companion object {
        // Older servers return the list directly. Newer ones also identify this session.
        fun parseList(json: Json, value: JsonElement): List<WsSessionItemDto> {
            val envelope = value as? JsonObject
            val current = envelope?.get("current_session_id")?.jsonPrimitive?.longOrNull
            return json.decodeFromJsonElement<List<WsSessionItemDto>>(envelope?.get("sessions") ?: value)
                .map { if (it.id == current) it.copy(isCurrent = true) else it }
        }
    }
}

@Serializable
data class OrdinaryE2eeIdentityDto(
    @SerialName("user_id") val userId: Long,
    val epoch: String,
    val dh: String,
    val ed: String,
)

@Serializable
data class OrdinaryE2eeChatStatusDto(
    val eligible: Boolean = false,
    val required: Boolean = false,
    val own: OrdinaryE2eeIdentityDto? = null,
    val peer: OrdinaryE2eeIdentityDto? = null,
)

@Serializable
data class OrdinaryE2eeStatusDto(
    val enabled: Boolean = true,
    val identity: OrdinaryE2eeIdentityDto? = null,
    val backup: String? = null,
)

@Serializable
data class WsLoginNiosIdResult(
    @SerialName("access_token") val accessToken: String,
    @SerialName("user_id") val userId: Long,
    @SerialName("nios_id") val niosId: String? = null,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("profile_created") val profileCreated: Boolean = false,
)

sealed interface WsConnectionState {
    data object Disconnected : WsConnectionState
    data object Connecting : WsConnectionState
    data object Handshaking : WsConnectionState
    data object Authenticating : WsConnectionState
    data object Connected : WsConnectionState
    data class Reconnecting(val attempt: Int) : WsConnectionState
    data class RegionUnavailable(val appealUrl: String) : WsConnectionState
    data class AuthRequired(val reason: String) : WsConnectionState
}

sealed interface WsPushEvent {
    data class NewMessage(val message: WsMessageDto) : WsPushEvent
    data class MessageEdited(val message: WsMessageDto) : WsPushEvent
    data class MessageDeleted(val chatId: Long, val messageId: Long) : WsPushEvent
    data class MessageReaction(val chatId: Long, val messageId: Long, val update: ReactionUpdate) : WsPushEvent
    data class ChatRead(val chatId: Long, val userId: Long?) : WsPushEvent
    data class ChatUpdated(val chatId: Long?) : WsPushEvent
    data object ChatStateChanged : WsPushEvent
    data class Typing(val chatId: Long, val userId: Long) : WsPushEvent
    data class UserStatus(val userId: Long, val isOnline: Boolean) : WsPushEvent
    data class RegionUnavailable(val appealUrl: String) : WsPushEvent
}
