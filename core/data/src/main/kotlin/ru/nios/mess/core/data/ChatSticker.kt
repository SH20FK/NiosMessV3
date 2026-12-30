package ru.nios.mess.core.data

import kotlinx.serialization.json.*

/** Only public sticker paths on the messenger origin may trigger an automatic image request. */
class ChatSticker private constructor(
    val id: Long, val url: String, val emoji: String, val mime: String, val setId: Long?,
) {
    fun encode(): JsonObject = buildJsonObject {
        put("id", id)
        put("url", url)
        put("emoji", emoji)
        put("media_type", mime)
        setId?.let { put("set_id", it) }
    }

    companion object {
        private val path = Regex("""(?:static|api/media)/stickers/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*""")
        fun decode(json: String): ChatSticker? = runCatching {
            parse(Json.parseToJsonElement(json).jsonObject)
        }.getOrNull()

        internal fun parse(item: JsonObject, parent: Long? = null): ChatSticker? = runCatching {
            val id = item.getValue("id").jsonPrimitive.long.also { require(it > 0) }
            val raw = item["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "static/" + item.getValue("file_path").jsonPrimitive.content
            val relative = raw.removePrefix("https://ni-os.ru/").removePrefix("/")
            require(relative.length <= 512 && path.matches(relative))
            val emoji = item["emoji"]?.jsonPrimitive?.contentOrNull.orEmpty().take(32).filterNot { it.isISOControl() }
            val mime = item["media_type"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "image/webp"
            require(mime in setOf("image/webp", "image/png", "image/jpeg", "image/gif", "image/avif", "video/webm", "video/mp4"))
            val set = item["set_id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: parent
            ChatSticker(id, "https://ni-os.ru/$relative", emoji, mime, set)
        }.getOrNull()
    }
}

class StickerPack internal constructor(val title: String, val stickers: List<ChatSticker>)

internal fun stickerPacks(result: JsonObject): List<StickerPack> =
    result.getValue("sets").jsonArray.take(200).mapNotNull { item ->
        val pack = item as? JsonObject ?: return@mapNotNull null
        val id = (pack["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
        val title = (pack["title"] as? JsonPrimitive)?.contentOrNull?.take(128) ?: "Стикеры"
        val list = (pack["stickers"] as? JsonArray).orEmpty().take(500)
            .mapNotNull { row -> (row as? JsonObject)?.let { ChatSticker.parse(it, id) } }
            .distinctBy { it.id }
        if (list.isEmpty()) null else StickerPack(title, list)
    }
