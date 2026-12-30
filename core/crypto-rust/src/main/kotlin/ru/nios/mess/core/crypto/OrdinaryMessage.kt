package ru.nios.mess.core.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import javax.crypto.BadPaddingException

private const val maxPacket = 2_097_152

/** Parse once to locate the sender epoch. Decrypt only after verifying the exact signed body. */
class OrdinaryMessage(
    private val encoded: String,
    chatId: Long,
    senderId: Long,
    replyId: Long?,
    editId: Long?,
) {
    private val envelope = encoded.packet(maxPacket)
    private val raw = envelope.string("body")
    private val body = Json.parseToJsonElement(raw).jsonObject
    val senderEpoch = body.string("epoch").also(::validateId)

    init {
        require(chatId > 0 && senderId > 0)
        require(body.number("v") == 1L && body.number("sender") == senderId && body.number("chat") == chatId)
        require(body["reply"] == JsonPrimitive(replyId) && body["edit"] == JsonPrimitive(editId))
        validateId(body.string("id"))
    }

    fun recipientEpoch(owner: Long): String =
        body.getValue("boxes").jsonObject.getValue(owner.toString()).jsonObject.string("epoch")

    fun open(owner: Long, keys: StoredIdentityKeys, senderEdB64: String): String =
        openBody(owner, keys, senderEdB64).text

    fun openBody(owner: Long, keys: StoredIdentityKeys, senderEdB64: String): OrdinaryBody {
        require(owner > 0 && (keys.ownerId == null || keys.ownerId == owner))
        OrdinaryWire.verify(senderEdB64, raw, envelope.string("signature"))
        val boxes = body.getValue("boxes").jsonObject
        val sender = body.number("sender")
        require(boxes.size in 1..2 && (boxes.size != 1 || sender == owner))
        require(boxes.getValue(sender.toString()).jsonObject.string("epoch") == senderEpoch)
        val recipient = boxes.getValue(owner.toString()).jsonObject
        require(recipient.string("epoch") == keys.epoch)
        val aad = binding(body)
        val info = "$aad:$owner:${keys.epoch}"
        val packet = recipient.string("box")
        require(packet.length == 80)
        val contentKey = try {
            keys.dhPrivateB64.bytes().useSecret { seed ->
                OrdinaryWire.wrap(seed, body.string("ephemeral"), info).useSecret { wrapKey ->
                    OrdinaryWire.open(wrapKey, packet, info, 60)
                }
            }
        } catch (_: BadPaddingException) {
            // First Android builds used a different KDF and AAD but the same signed envelope.
            // Rust must authenticate that format independently, including its signature.
            return OrdinaryBody(NiosCryptoEngine.openMessage(encoded, owner, keys.dhPrivateB64, senderEdB64).plaintext)
        }
        return contentKey.useSecret { key ->
            require(key.size == 32)
            OrdinaryWire.open(key, body.string("cipher"), aad, maxPacket)
                .useSecret { OrdinaryBody.decode(it.parseObject()) }
        }
    }

    companion object {
        private fun binding(header: JsonObject): String = buildJsonArray {
            add(JsonPrimitive("niosmess-message-v1"))
            for (name in listOf("chat", "sender", "epoch", "id", "reply", "edit", "ephemeral")) {
                add(header.getValue(name))
            }
        }.toString()

        /** Compatible with Flutter's OrdinaryCodec.encrypt, including replies and saved messages. */
        fun seal(
            chatId: Long,
            senderId: Long,
            keys: StoredIdentityKeys,
            peer: OrdinaryIdentity,
            replyId: Long?,
            text: String,
            attachment: OrdinaryAttachment? = null,
            editId: Long? = null,
            sticker: JsonObject? = null,
        ): String {
            require(keys.registeredOnServer && chatId > 0 && text.length <= 1_048_576)
            require(keys.ownerId == null || keys.ownerId == senderId)
            require(editId == null || editId > 0)
            val payload = OrdinaryBody(text, attachment, sticker)
            val sender = OrdinaryIdentity(senderId, keys.epoch, keys.dhPublicB64, keys.edPublicB64)
            if (peer.userId == senderId) require(peer == sender)
            val raw = OrdinaryWire.secret().useSecret { ephemeral ->
                val header = buildJsonObject {
                    put("v", 1)
                    put("chat", chatId)
                    put("sender", senderId)
                    put("epoch", keys.epoch)
                    put("id", UUID.randomUUID().toString())
                    put("reply", JsonPrimitive(replyId))
                    put("edit", JsonPrimitive(editId))
                    put("ephemeral", OrdinaryWire.dhPublic(ephemeral))
                }
                val aad = binding(header)
                OrdinaryWire.secret().useSecret { key ->
                    val boxes = buildJsonObject {
                        for (recipient in setOf(sender, peer)) {
                            val info = "$aad:${recipient.userId}:${recipient.epoch}"
                            val box = OrdinaryWire.wrap(ephemeral, recipient.dh, info).useSecret {
                                OrdinaryWire.seal(it, key, info)
                            }
                            put(recipient.userId.toString(), buildJsonObject {
                                put("epoch", recipient.epoch)
                                put("box", box)
                            })
                        }
                    }
                    val cipher = payload.encode().toString().encodeToByteArray()
                        .useSecret { OrdinaryWire.seal(key, it, aad) }
                    buildJsonObject {
                        header.forEach { (name, value) -> put(name, value) }
                        put("boxes", boxes)
                        put("cipher", cipher)
                    }.toString()
                }
            }
            return buildJsonObject {
                put("body", raw)
                put("signature", OrdinaryWire.sign(keys.edSeedB64, raw))
            }.toString().encodeToByteArray().b64().also { require(it.length <= maxPacket) }
        }
    }
}
