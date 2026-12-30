package ru.nios.mess.ui.support

import kotlinx.serialization.json.*

internal const val SubjectLimit = 160
internal const val MessageLimit = 8000

internal data class TicketMessage(val fromSupport: Boolean, val body: String)

internal data class SupportTicket(
    val id: Long,
    val subject: String,
    val status: String,
    val body: String = "",
    val resolution: String = "",
    val messages: List<TicketMessage> = emptyList(),
) {
    val closed get() = status in setOf("closed", "resolved")
    val label get() = when (status) {
        "closed" -> "Закрыта"
        "resolved" -> "Решена"
        "open" -> "Открыта"
        "pending", "in_progress" -> "В работе"
        else -> "Статус неизвестен"
    }
}

internal fun ticketPayload(subject: String, body: String, copyright: Boolean): JsonObject {
    require(subject.isNotBlank() && subject.length <= SubjectLimit)
    require(body.isNotBlank() && body.length <= MessageLimit)
    return buildJsonObject {
        put("ticket_type", if (copyright) "copyright" else "support")
        put("subject", subject.trim())
        put("body", body.trim())
    }
}

internal fun SupportTicket.replyPayload(body: String): JsonObject {
    require(id > 0 && !closed && body.isNotBlank() && body.length <= MessageLimit)
    return buildJsonObject {
        put("ticket_id", id)
        put("body", body.trim())
    }
}

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.checked(owner: Long): JsonObject {
    require(owner > 0 && (get("error") == null || get("error") == JsonNull))
    require(get("ok")?.jsonPrimitive?.booleanOrNull != false)
    for (field in listOf("user_id", "owner_id")) {
        if (field in this) require(getValue(field).jsonPrimitive.longOrNull == owner)
    }
    return this
}

private fun JsonObject.ticket(owner: Long, previous: SupportTicket? = null): SupportTicket {
    checked(owner)
    val id = requireNotNull((get("id") ?: get("ticket_id"))?.jsonPrimitive?.longOrNull)
    require(id > 0 && (previous == null || previous.id == id))
    if ("ticket_id" in this) require(getValue("ticket_id").jsonPrimitive.longOrNull == id)
    val messages = (get("messages") as? JsonArray)?.mapNotNull { item ->
        val message = item.jsonObject
        if ("ticket_id" in message) require(message.getValue("ticket_id").jsonPrimitive.longOrNull == id)
        val role = message.string("sender_role")
        if (role != "user" && role != "support") return@mapNotNull null
        if (role == "user" && message["sender_id"] != null && message["sender_id"] != JsonNull) {
            require(message.getValue("sender_id").jsonPrimitive.longOrNull == owner)
        }
        TicketMessage(role == "support", message.string("body") ?: return@mapNotNull null)
    }
    return SupportTicket(
        id, string("subject") ?: previous?.subject ?: "Заявка №$id",
        string("status")?.lowercase() ?: previous?.status.orEmpty(),
        string("body") ?: previous?.body.orEmpty(),
        string("resolution") ?: previous?.resolution.orEmpty(),
        messages ?: previous?.messages.orEmpty(),
    )
}

internal fun JsonElement.ticketList(owner: Long): List<SupportTicket> {
    require(owner > 0)
    val items = if (this is JsonArray) this else jsonObject.checked(owner).getValue("tickets").jsonArray
    return items.take(50).map { it.jsonObject.ticket(owner) }.distinctBy { it.id }
}

internal fun JsonElement.ticketDetails(owner: Long, previous: SupportTicket): SupportTicket {
    val result = jsonObject.checked(owner)
    return (result["ticket"] ?: result).jsonObject.ticket(owner, previous)
}

internal fun JsonElement.createdTicket(owner: Long, request: JsonObject): SupportTicket {
    val result = jsonObject.checked(owner)
    val ticket = (result["ticket"] ?: result).jsonObject.ticket(owner)
    return ticket.copy(subject = request.getValue("subject").jsonPrimitive.content,
        body = request.getValue("body").jsonPrimitive.content)
}
