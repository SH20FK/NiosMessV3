package ru.nios.mess.core.crypto

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.UUID

private const val prefix = "niosmess-e2e:"
private fun binding(userId: Long, request: String, target: String) = "niosmess-pair-v1:$userId:$request:$target"

class PairingApproval internal constructor(
    val requestId: String,
    val targetKey: String,
    val packet: String,
    val signature: String,
)

/** Only the random request id and public target key are submitted to pair_start. */
class OrdinaryPairing(private val owner: Long) : AutoCloseable {
    init { require(owner > 0) }

    private val seed = OrdinaryWire.secret()
    private val salt = OrdinaryWire.secret()
    private var closed = false
    val requestId: String = UUID.randomUUID().toString()
    val targetKey = OrdinaryWire.dhPublic(seed)

    @Synchronized
    fun code(): String {
        check(!closed)
        val data = buildJsonObject {
            put("v", 1)
            put("user_id", owner)
            put("request_id", requestId)
            put("target_key", targetKey)
            put("secret", salt.b64())
        }
        return data.toString().encodeToByteArray().useSecret { prefix + Base64.getUrlEncoder().encodeToString(it) }
    }

    @Synchronized
    fun receive(packet: String, identity: OrdinaryIdentity, backup: String): StoredIdentityKeys {
        check(!closed)
        require(identity.userId == owner)
        val envelope = packet.packet()
        val aad = binding(owner, requestId, targetKey)
        val payload = OrdinaryWire.wrap(seed, envelope.string("ephemeral"), aad, salt).useSecret { key ->
            OrdinaryWire.open(key, envelope.string("cipher"), aad).useSecret { it.parseObject() }
        }
        // Authenticate the server backup independently. Never install raw keys from the relay.
        val keys = OrdinaryBackup.restore(identity, backup, payload.string("recovery"))
        require(payload.getValue("keys").jsonObject == keys.secretFields(owner))
        close()
        return keys
    }

    @Synchronized
    override fun close() {
        seed.fill(0)
        salt.fill(0)
        closed = true
    }

    companion object {
        fun approve(userId: Long, keys: StoredIdentityKeys, code: String): PairingApproval {
            require(keys.registeredOnServer && code.length <= 2048)
            require(keys.ownerId == null || keys.ownerId == userId)
            val text = code.trim()
            require(text.startsWith(prefix))
            val offer = Base64.getUrlDecoder().decode(text.removePrefix(prefix)).useSecret { it.parseObject() }
            require(offer.number("v") == 1L && offer.number("user_id") == userId)
            val request = offer.string("request_id").also(::validateId)
            val target = offer.string("target_key")
            val aad = binding(userId, request, target)
            val packet = OrdinaryWire.secret().useSecret { ephemeral ->
                val cipher = offer.string("secret").bytes().useSecret { salt ->
                    OrdinaryWire.wrap(ephemeral, target, aad, salt).useSecret { key ->
                        // Manual Flutter pairing only transfers the current identity and recovery code.
                        // Historical keys belong to the separate auto-enrollment protocol.
                        buildJsonObject {
                            put("keys", keys.secretFields(userId))
                            put("recovery", OrdinaryBackup.code(keys))
                        }.toString().encodeToByteArray().useSecret { OrdinaryWire.seal(key, it, aad) }
                    }
                }
                buildJsonObject {
                    put("ephemeral", OrdinaryWire.dhPublic(ephemeral))
                    put("cipher", cipher)
                }.toString().encodeToByteArray().b64()
            }
            return PairingApproval(request, target, packet, OrdinaryWire.sign(keys.edSeedB64, "$aad:$packet"))
        }
    }
}
