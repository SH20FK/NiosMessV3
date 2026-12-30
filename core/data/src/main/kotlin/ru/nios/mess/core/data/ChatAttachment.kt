package ru.nios.mess.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import ru.nios.mess.core.crypto.OrdinaryAttachment

/** Stored only inside the protected outbox or the encrypted message column. */
@Serializable
data class ChatAttachment(
    val name: String,
    val mime: String? = null,
    val size: Long? = null,
    val kind: String = "media",
    internal val fileKey: String? = null,
    internal val uploadId: String? = null,
) {
    internal fun sealedMetadata() = fileKey?.let { OrdinaryAttachment(it, name, size, kind, mime) }
    internal fun encode() = Json.encodeToString(this)
    override fun toString() = "ChatAttachment(kind=$kind, size=$size)"
    companion object {
        internal fun decode(raw: String) = Json.decodeFromString<ChatAttachment>(raw)
        internal fun cleanName(input: String?) = input.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
            .trim().trim('.').take(180).ifBlank { "Вложение" }
    }
}

fun MessageEntity.fileInfo(): ChatAttachment? =
    attachment?.let { runCatching { ChatAttachment.decode(it) }.getOrNull() }
        ?: if (!isE2ee && mediaUrl != null && !isDeleted) ChatAttachment("Вложение", kind = msgType) else null
