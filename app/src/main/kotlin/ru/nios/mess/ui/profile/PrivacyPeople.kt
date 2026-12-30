package ru.nios.mess.ui.profile

import kotlinx.serialization.json.*
import ru.nios.mess.core.network.PrivacyRuleDto
import ru.nios.mess.core.network.PrivacySettingsDto

internal const val ExceptionLimit = 500

internal enum class PrivacyList(val title: String) {
    Always("Всегда разрешать"),
    Never("Никогда не разрешать"),
    Blocked("Заблокированные"),
}

internal data class PrivacyPerson(
    val id: Long,
    val username: String = "",
    val name: String = "",
    val avatar: String? = null,
) {
    val label get() = name.ifBlank { username.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "ID $id" }
    fun canBlock(owner: Long) = id > 0 && id != owner && username.isNotBlank() &&
        !username.removePrefix("@").equals("support", ignoreCase = true)
}

internal fun JsonObject.privacyPerson(): PrivacyPerson {
    val id = getValue("id").jsonPrimitive.long
    require(id > 0)
    return PrivacyPerson(
        id,
        get("username")?.jsonPrimitive?.contentOrNull.orEmpty().trim().removePrefix("@"),
        get("display_name")?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
        get("avatar_url")?.jsonPrimitive?.contentOrNull,
    )
}

// A blocked account may have disappeared from the public directory.
internal fun JsonObject.blockedPeople(owner: Long): List<PrivacyPerson> {
    require(get("user_ids") is JsonArray || get("users") is JsonArray)
    val people = get("users")?.jsonArray.orEmpty().map { it.jsonObject.privacyPerson() }.associateBy { it.id }
    val ids = get("user_ids")?.jsonArray?.map { it.jsonPrimitive.long } ?: people.keys
    return ids.distinct().filter { it > 0 && it != owner }.map { people[it] ?: PrivacyPerson(it) }
}

internal fun JsonObject.confirmsBlock(id: Long, blocked: Boolean): Boolean =
    get("user_id")?.jsonPrimitive?.longOrNull == id && get("blocked")?.jsonPrimitive?.booleanOrNull == blocked

internal fun PrivacyRuleDto.withException(id: Long, destination: PrivacyList?): PrivacyRuleDto {
    require(destination != PrivacyList.Blocked && id > 0)
    return copy(
        alwaysAllow = if (destination == PrivacyList.Always) (alwaysAllow + id).distinct() else alwaysAllow.filterNot { it == id },
        neverAllow = if (destination == PrivacyList.Never) (neverAllow + id).distinct() else neverAllow.filterNot { it == id },
    )
}

internal fun PrivacyRuleDto.validExceptions(owner: Long): Boolean {
    val allow = alwaysAllow.toSet()
    val deny = neverAllow.toSet()
    return alwaysAllow.size <= ExceptionLimit && neverAllow.size <= ExceptionLimit &&
        allow.size == alwaysAllow.size && deny.size == neverAllow.size &&
        allow.none { it <= 0 || it == owner || it in deny } && deny.none { it <= 0 || it == owner }
}

// Older servers omit the revision. Still compare the rule itself, including both lists.
internal fun PrivacySettingsDto.matchesOriginal(original: PrivacyRuleDto, originalRevision: Long): Boolean {
    if (originalRevision > 0 && originalRevision != revision) return false
    val current = rules.singleOrNull { it.key == original.key } ?: return false
    return current.policy == original.policy &&
        current.alwaysAllow.sorted() == original.alwaysAllow.sorted() &&
        current.neverAllow.sorted() == original.neverAllow.sorted()
}
