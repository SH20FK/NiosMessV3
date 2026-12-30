package ru.nios.mess.core.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)

internal fun String.bytes(size: Int = 32): ByteArray {
    require(length <= 4 * ((size + 2) / 3))
    return Base64.getDecoder().decode(this).also { require(it.size == size) }
}

internal fun String.packet(maxSize: Int = 32768): JsonObject {
    require(length <= 4 * ((maxSize + 2) / 3))
    return Base64.getDecoder().decode(this).let { bytes ->
        require(bytes.size <= maxSize)
        Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
    }
}

internal fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.let {
    require(it.isString)
    it.content
}

internal fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.let {
    require(!it.isString)
    it.long
}

internal fun validateId(value: String) {
    require(value.length == 36 && UUID.fromString(value).toString() == value)
}

internal inline fun <T> ByteArray.useSecret(block: (ByteArray) -> T): T = try {
    block(this)
} finally {
    fill(0)
}

/** Packet layout and domain strings follow Flutter's OrdinaryCodec. No custom JCA provider. */
internal object OrdinaryWire {
    private val random = SecureRandom()

    fun secret() = ByteArray(32).also { random.nextBytes(it) }

    fun dhPublic(seed: ByteArray) = ByteArray(32).also { X25519.generatePublicKey(seed, 0, it, 0) }.b64()

    fun edPublic(seed: ByteArray) = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }.b64()

    fun sign(seedB64: String, data: String): String = seedB64.bytes().useSecret { seed ->
        val bytes = data.encodeToByteArray()
        ByteArray(64).also { Ed25519.sign(seed, 0, bytes, 0, bytes.size, it, 0) }.b64()
    }

    fun verify(publicB64: String, data: String, signature: String) {
        val bytes = data.encodeToByteArray()
        require(Ed25519.verify(signature.bytes(64), 0, publicB64.bytes(), 0, bytes, 0, bytes.size))
    }

    fun wrap(
        seed: ByteArray,
        peer: String,
        binding: String,
        salt: ByteArray = "niosmess-ordinary-v1".encodeToByteArray(),
    ): ByteArray = ByteArray(32).useSecret { shared ->
        require(X25519.calculateAgreement(seed, 0, peer.bytes(), 0, shared, 0))
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(shared, salt, binding.encodeToByteArray()))
        ByteArray(32).also { hkdf.generateBytes(it, 0, it.size) }
    }

    fun seal(key: ByteArray, plaintext: ByteArray, aad: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad.encodeToByteArray())
        return (nonce + cipher.doFinal(plaintext)).b64()
    }

    fun open(key: ByteArray, packet: String, aad: String, maxSize: Int = 32768): ByteArray {
        require(packet.length <= 4 * ((maxSize + 2) / 3))
        val packed = Base64.getDecoder().decode(packet)
        require(packed.size in 28..maxSize)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, packed, 0, 12))
        if (aad.isNotEmpty()) cipher.updateAAD(aad.encodeToByteArray())
        return cipher.doFinal(packed, 12, packed.size - 12)
    }
}
