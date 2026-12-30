package ru.nios.mess.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import ru.nios.mess.core.crypto.OrdinaryIdentity

fun OrdinaryE2eeIdentityDto.publicIdentity() = OrdinaryIdentity(userId, epoch, dh, ed)

private val statusJson = Json { ignoreUnknownKeys = true }

/** Only an explicit null identity on a valid response permits first-device enrollment. */
fun JsonElement.ordinaryStatus(userId: Long): OrdinaryE2eeStatusDto {
    val data = jsonObject
    require("identity" in data && "error" !in data)
    val enabled = when (data["enabled"]) {
        JsonPrimitive(1), JsonPrimitive(true) -> true
        JsonPrimitive(0), JsonPrimitive(false) -> false
        else -> error("Invalid ordinary encryption status")
    }
    val status = statusJson.decodeFromJsonElement<OrdinaryE2eeStatusDto>(
        JsonObject(data + ("enabled" to JsonPrimitive(enabled))),
    )
    if (status.identity == null) {
        require(status.backup == null)
    } else {
        require(status.identity.publicIdentity().userId == userId)
    }
    return status
}
