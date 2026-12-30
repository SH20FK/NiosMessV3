package ru.nios.mess.core.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.BadPaddingException

data class OrdinaryIdentity(val userId: Long, val epoch: String, val dh: String, val ed: String) {
    init {
        require(userId > 0)
        validateId(epoch)
        dh.bytes()
        ed.bytes()
    }

    fun matches(keys: StoredIdentityKeys?): Boolean =
        keys != null && (keys.ownerId == null || keys.ownerId == userId) &&
            keys.epoch == epoch && keys.dhPublicB64 == dh && keys.edPublicB64 == ed

    // Field order is part of Flutter's backup authentication data and displayed fingerprint.
    private fun canonical() = buildJsonObject {
        put("user_id", userId)
        put("epoch", epoch)
        put("dh", dh)
        put("ed", ed)
    }.toString()

    internal fun backupBinding(): String = "niosmess-backup-v1:" + canonical()

    fun fingerprint(): String = MessageDigest.getInstance("SHA-256")
        .digest(canonical().encodeToByteArray())
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        .uppercase().chunked(4).joinToString(" ")
}

internal fun StoredIdentityKeys.secretFields(userId: Long) = buildJsonObject {
    put("user_id", userId)
    put("epoch", epoch)
    put("dh_seed", dhPrivateB64)
    put("ed_seed", edSeedB64)
}

/** Recovery codes never leave the device except inside an approved E2EE pairing packet. */
object OrdinaryBackup {
    fun create(userId: Long): StoredIdentityKeys =
        OrdinaryWire.secret().useSecret { dh ->
            OrdinaryWire.secret().useSecret { ed ->
                val identity = OrdinaryIdentity(
                    userId, UUID.randomUUID().toString(), OrdinaryWire.dhPublic(dh), OrdinaryWire.edPublic(ed),
                )
                val payload = buildJsonObject {
                    put("user_id", userId)
                    put("epoch", identity.epoch)
                    put("dh_seed", dh.b64())
                    put("ed_seed", ed.b64())
                }
                OrdinaryWire.secret().useSecret { recovery ->
                    val backup = payload.toString().encodeToByteArray().useSecret { plain ->
                        OrdinaryWire.seal(recovery, plain, identity.backupBinding())
                    }
                    material(identity, dh.b64(), ed.b64(), recovery, backup, registered = false)
                }
            }
        }

    fun code(keys: StoredIdentityKeys): String = keys.backupKeyB64.bytes().useSecret {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }

    fun restore(identity: OrdinaryIdentity, backup: String, code: String): StoredIdentityKeys {
        require(code.length <= 128)
        val normalized = code.trim().replace('+', '-').replace('/', '_')
        require(normalized.length in 43..44)
        return Base64.getUrlDecoder().decode(normalized).useSecret { recovery ->
            require(recovery.size == 32)
            require(Base64.getUrlEncoder().withoutPadding().encodeToString(recovery) == normalized.trimEnd('='))
            val (dh, ed) = decode(identity, backup, recovery)
            // Authenticate both restored seeds against the account's current public identity,
            // even for early Android backups that did not bind the user as associated data.
            require(dh.bytes().useSecret { OrdinaryWire.dhPublic(it) } == identity.dh)
            require(ed.bytes().useSecret { OrdinaryWire.edPublic(it) } == identity.ed)
            material(identity, dh, ed, recovery, backup, registered = true)
        }
    }

    private fun decode(identity: OrdinaryIdentity, backup: String, recovery: ByteArray): Pair<String, String> {
        val plain = try {
            OrdinaryWire.open(recovery, backup, identity.backupBinding())
        } catch (_: BadPaddingException) {
            // Older V3 builds stored a different authenticated structure with no associated data.
            val old = OrdinaryWire.open(recovery, backup, "").useSecret { it.parseObject() }
            require(old.keys == setOf("epoch", "dh_private_b64", "ed_seed_b64"))
            require(old.string("epoch") == identity.epoch)
            return old.string("dh_private_b64") to old.string("ed_seed_b64")
        }
        val payload = plain.useSecret { it.parseObject() }
        require(payload.number("user_id") == identity.userId && payload.string("epoch") == identity.epoch)
        return payload.string("dh_seed") to payload.string("ed_seed")
    }

    private fun material(
        pub: OrdinaryIdentity,
        dh: String,
        ed: String,
        recovery: ByteArray,
        backup: String,
        registered: Boolean,
    ): StoredIdentityKeys {
        val binding = "niosmess-register-v1:${pub.userId}:${pub.epoch}:${pub.dh}:${pub.ed}:$backup"
        return StoredIdentityKeys(
            pub.epoch, dh, pub.dh, ed, pub.ed, recovery.b64(), backup,
            OrdinaryWire.sign(ed, binding), registeredOnServer = registered, ownerId = pub.userId,
        )
    }
}

internal fun ByteArray.parseObject(): JsonObject =
    Json.parseToJsonElement(decodeToString(throwOnInvalidSequence = true)).jsonObject
