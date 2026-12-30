package ru.nios.mess.ui.people

import kotlinx.serialization.json.*
import ru.nios.mess.core.data.ChatEntity
import ru.nios.mess.ui.profile.PrivacyPerson
import ru.nios.mess.ui.profile.privacyPerson
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class Person(
    val identity: PrivacyPerson,
    val blockedByMe: Boolean,
    val blockedByUser: Boolean,
    val online: Boolean,
    val bot: Boolean,
    val fields: List<Pair<String, String>>,
) {
    val blocked get() = blockedByMe || blockedByUser

    fun canReport(owner: Long) = identity.canBlock(owner) && identity.id !in systemIds &&
        identity.username.lowercase() !in systemNames

    // Drop previously public details immediately. Only get_profile may restore them.
    fun withBlock(value: Boolean) = copy(
        identity = identity.copy(avatar = null), blockedByMe = value, online = false, fields = emptyList(),
    )
}

private val systemIds = setOf(1L, 2L, 20L)
private val systemNames = setOf("support", "niosadmin", "botcreator", "niosai", "nios_ai")
private val days = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
private val dayNames = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
private val dateFormat = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }
    ?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

private fun JsonObject.hours(): String = days.mapIndexedNotNull { index, day ->
    val ranges = (get(day) as? JsonArray)?.take(4)?.mapNotNull { interval ->
        if (interval !is JsonArray || interval.size != 2) return@mapNotNull null
        runCatching {
            val start = LocalTime.parse(interval[0].jsonPrimitive.content)
            val end = LocalTime.parse(interval[1].jsonPrimitive.content)
            if (start < end) "$start–$end" else null
        }.getOrNull()
    }.orEmpty()
    if (ranges.isEmpty()) null else "${dayNames[index]}  ${ranges.joinToString()}"
}.joinToString("\n")

internal fun JsonObject.toPerson(expectedId: Long? = null): Person {
    val user = privacyPerson()
    require(user.username.isNotBlank() && (expectedId == null || user.id == expectedId))
    val mine = get("is_blocked_by_me")?.jsonPrimitive?.booleanOrNull == true
    val theirs = get("is_blocked_by_user")?.jsonPrimitive?.booleanOrNull == true ||
        (!mine && get("is_blocked")?.jsonPrimitive?.booleanOrNull == true)
    val visible = !mine && !theirs
    val details = buildList {
        if (visible) {
            text("bio")?.let { add("О себе" to it) }
            text("phone_number")?.let { add("Телефон" to it) }
            text("birthday")?.let { date ->
                runCatching { LocalDate.parse(date).format(dateFormat) }.getOrNull()?.let { add("День рождения" to it) }
            }
            (get("working_hours") as? JsonObject)?.hours()?.takeIf(String::isNotBlank)?.let {
                add("Часы работы" to it)
            }
            get("subscribers_count")?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }?.let {
                add("Подписчики" to it.toString())
            }
            val badges = (get("badges") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("name") }
            if (!badges.isNullOrEmpty()) add("Значки" to badges.take(2).joinToString())
        }
    }
    return Person(
        user.copy(avatar = user.avatar?.takeIf { visible && (it.startsWith("/") || it.startsWith("https://")) }),
        mine, theirs, visible && get("is_online")?.jsonPrimitive?.booleanOrNull == true,
        get("is_bot")?.jsonPrimitive?.booleanOrNull == true, details,
    )
}

internal enum class ReportReason(val code: String, val label: String) {
    Spam("spam", "Спам"),
    Scam("scam", "Мошенничество"),
    Illegal("illegal", "Незаконный контент"),
    Copyright("copyright", "Нарушение авторских прав"),
    Doxing("doxing", "Публикация личных данных"),
    Swatting("swatting", "Ложный вызов экстренных служб"),
}

internal fun ChatEntity.isReportChat(userId: Long) = id > 0 && !isSaved && !isSecret &&
    chatType == "direct" && partnerUserId == userId

internal fun Person.reportRequest(owner: Long, chat: ChatEntity, reason: ReportReason): JsonObject {
    require(owner > 0 && canReport(owner) && chat.isReportChat(identity.id))
    return buildJsonObject {
        put("chat_id", chat.id)
        put("reported_user_id", identity.id)
        put("reason", reason.code)
        putJsonArray("message_ids") {}
    }
}
