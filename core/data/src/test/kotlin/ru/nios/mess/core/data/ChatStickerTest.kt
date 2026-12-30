package ru.nios.mess.core.data

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatStickerTest {
    private fun item(url: String) = buildJsonObject {
        put("id", 72)
        put("url", url)
        put("emoji", "🦊")
        put("media_type", "image/webp")
        put("untrusted", "drop")
    }

    @Test fun listKeepsSetAndCanonicalPublicPath() {
        val record = item("/api/media/stickers/set_1/file-2.webp")
        val response = buildJsonObject {
            putJsonArray("sets") {
                addJsonObject {
                    put("title", "Лиса")
                    put("id", 9)
                    put("stickers", JsonArray(listOf(record, record, JsonNull)))
                }
            }
        }
        val obj = stickerPacks(response).single().stickers.single().encode()
        assertFalse("untrusted" in obj)
        val sticker = requireNotNull(ChatSticker.decode(obj.toString()))
        assertEquals(9L, sticker.setId)
        assertEquals("https://ni-os.ru/api/media/stickers/set_1/file-2.webp", sticker.url)
    }

    @Test fun untrustedSourcesCannotTriggerImageLoads() {
        val urls = listOf("https://example.com/static/stickers/a.webp", "https://ni-os.ru@else.com/static/stickers/a.png",
            "/static/avatars/a.png", "/static/stickers/../private", "/static/stickers/%2E%2E/file",
            "/static/stickers/a.png?query", "//example.com/static/stickers/a.webp")
        for (url in urls) assertNull(ChatSticker.parse(item(url)))
    }
}
