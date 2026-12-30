package ru.nios.mess.ui.folders

import kotlinx.serialization.json.*
import ru.nios.mess.core.data.ChatEntity
import java.util.UUID

internal data class ChatFolder(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val position: Int = 0,
    val version: Long = 0,
    val ids: Set<Long> = emptySet(),
    val types: Set<String> = emptySet(),
    val unread: Boolean = false,
    val rules: JsonObject = JsonObject(emptyMap()),
) {
    val valid get() = title.trim().let { it.isNotEmpty() && it.codePointCount(0, it.length) <= 40 } &&
        ids.size <= 500 && types.size <= 4 && (ids.isNotEmpty() || types.isNotEmpty())

    fun matches(chat: ChatEntity) = (!unread || chat.unreadCount > 0 || chat.markedUnread) &&
        (chat.id in ids || chat.chatType in types)

    fun toggle(chatId: Long) = copy(ids = when {
        chatId in ids -> ids - chatId
        ids.size < 500 -> ids + chatId
        else -> ids
    })

    fun payload() = buildJsonObject {
        put("id", id)
        put("title", title.trim())
        put("position", position)
        put("version", version)
        put("rules", buildJsonObject {
            rules.forEach { (key, value) -> put(key, value) }
            put("chat_ids", JsonArray(ids.map { JsonPrimitive(it) }))
            put("types", JsonArray(types.map { JsonPrimitive(it) }))
            put("unread_only", unread)
        })
    }
}

internal fun parseFolders(response: JsonObject): List<ChatFolder> {
    val entries = response.getValue("folders").jsonArray
    require(entries.size <= 30)
    return entries.map { entry ->
        val obj = entry.jsonObject
        val rules = obj.getValue("rules").jsonObject
        ChatFolder(
            id = obj.getValue("id").jsonPrimitive.content.also { UUID.fromString(it) },
            title = requireNotNull(obj.getValue("title").jsonPrimitive.contentOrNull),
            position = obj.getValue("position").jsonPrimitive.int,
            version = obj.getValue("version").jsonPrimitive.long,
            ids = rules["chat_ids"]?.jsonArray.orEmpty().map { it.jsonPrimitive.long }.toSet(),
            types = rules["types"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet(),
            unread = rules["unread_only"]?.jsonPrimitive?.boolean ?: false,
            rules = rules,
        )
    }.sortedBy { it.position }.also { require(it.distinctBy(ChatFolder::id).size == it.size) }
}
