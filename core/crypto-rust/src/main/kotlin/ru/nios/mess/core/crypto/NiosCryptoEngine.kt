package ru.nios.mess.core.crypto

import uniffi.nios_crypto.LocalIdentityMaterial
import uniffi.nios_crypto.OpenedMessage
import uniffi.nios_crypto.PeerPublicIdentity
import uniffi.nios_crypto.PkcePair
import uniffi.nios_crypto.SealMessageRequest
import uniffi.nios_crypto.WsKeypair
import uniffi.nios_crypto.computeKeyFingerprint
import uniffi.nios_crypto.createE2eeIdentity
import uniffi.nios_crypto.decryptWsFrame
import uniffi.nios_crypto.deriveWsTransportKey
import uniffi.nios_crypto.encryptWsFrame
import uniffi.nios_crypto.generatePkcePair
import uniffi.nios_crypto.generateWsKeypair
import uniffi.nios_crypto.openOrdinaryMessage
import uniffi.nios_crypto.sealOrdinaryMessage

/**
 * Kotlin facade over the UniFFI-generated Rust cryptography core (`libnios_crypto.so`).
 * Enforces basic boundary validation before crossing FFI.
 */
object NiosCryptoEngine {
    private const val MAX_FRAME_BYTES = 4 * 1024 * 1024

    fun createPkcePair(): PkcePair = generatePkcePair()

    fun newWsKeypair(): WsKeypair = generateWsKeypair()

    fun deriveTransportKey(clientPrivateB64: String, serverPublicB64: String): String {
        require(clientPrivateB64.isNotBlank() && serverPublicB64.isNotBlank()) {
            "WS key material must not be blank"
        }
        return deriveWsTransportKey(clientPrivateB64, serverPublicB64)
    }

    fun encryptFrame(transportKeyB64: String, plaintextJson: String): String {
        require(plaintextJson.length <= MAX_FRAME_BYTES) { "WS frame exceeds 4 MiB limit" }
        return encryptWsFrame(transportKeyB64, plaintextJson)
    }

    fun decryptFrame(transportKeyB64: String, rawFrame: String): String {
        require(rawFrame.length <= MAX_FRAME_BYTES) { "WS frame exceeds 4 MiB limit" }
        return decryptWsFrame(transportKeyB64, rawFrame)
    }

    fun newIdentity(userId: Long): LocalIdentityMaterial {
        require(userId > 0) { "userId must be positive" }
        return createE2eeIdentity(userId)
    }

    fun sealMessage(request: SealMessageRequest): String {
        require(request.plaintext.length <= MAX_FRAME_BYTES) { "Message exceeds 4 MiB limit" }
        return sealOrdinaryMessage(request)
    }

    fun openMessage(
        e2eeContentB64: String,
        ownUserId: Long,
        ownDhPrivateB64: String,
        expectedSenderEdB64: String? = null,
    ): OpenedMessage {
        require(e2eeContentB64.length <= MAX_FRAME_BYTES) { "E2EE envelope exceeds 4 MiB limit" }
        return openOrdinaryMessage(e2eeContentB64, ownUserId, ownDhPrivateB64, expectedSenderEdB64)
    }

    fun fingerprint(dhPublicB64: String, edPublicB64: String): String =
        computeKeyFingerprint(dhPublicB64, edPublicB64)
}
