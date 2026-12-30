package ru.nios.mess.core.crypto

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private val mediaKinds = setOf("media", "voice", "circle")
private val mimePattern = Regex("[a-zA-Z0-9!#$&^_.+-]{1,127}/[a-zA-Z0-9!#$&^_.+-]{1,127}")

/** The key belongs only in the encrypted envelope. Treat the name as display text, never as a path. */
data class OrdinaryAttachment(
    val fileKey: String,
    val name: String? = null,
    val size: Long? = null,
    val mediaKind: String = "media",
    val mimeType: String? = null,
) {
    init {
        fileKey.bytes().fill(0)
        require(size == null || size >= 0)
        require(name == null || (name.length <= 1024 && name.none { it.isISOControl() }))
        require(mediaKind in mediaKinds)
        require(mimeType == null || mimePattern.matches(mimeType))
    }

    override fun toString() = "OrdinaryAttachment(mediaKind=$mediaKind)"
}

/** Authenticated Flutter content. No attachment can be inferred from outer, unsigned media fields. */
data class OrdinaryBody(
    val text: String,
    val attachment: OrdinaryAttachment? = null,
    val sticker: JsonObject? = null,
) {
    init {
        require(attachment == null || sticker == null)
    }

    override fun toString() = "OrdinaryBody(attachment=${attachment != null}, sticker=${sticker != null})"

    internal fun encode(): JsonObject = buildJsonObject {
        put("text", text)
        attachment?.let { file ->
            put("file_key", file.fileKey)
            file.name?.let { put("name", it) }
            file.size?.let { put("size", it) }
            put("media_kind", file.mediaKind)
            file.mimeType?.let { put("mime_type", it) }
        }
        sticker?.let { put("sticker", it) }
    }

    internal companion object {
        fun decode(json: JsonObject): OrdinaryBody {
            fun field(key: String) = json[key]?.takeUnless { it == JsonNull }
            fun string(key: String) = field(key)?.let { json.string(key) }

            val attachment = string("file_key")?.let { key ->
                OrdinaryAttachment(
                    fileKey = key,
                    name = string("name"),
                    size = field("size")?.let { json.number("size") },
                    mediaKind = string("media_kind")?.takeIf { it in mediaKinds } ?: "media",
                    mimeType = string("mime_type")?.takeIf(mimePattern::matches),
                )
            }
            return OrdinaryBody(json.string("text"), attachment, field("sticker")?.jsonObject)
        }
    }
}
