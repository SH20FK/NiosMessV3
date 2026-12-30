package ru.nios.mess.core.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/** Flutter OrdinaryCodec v1. The revision is used only for the server's compare-and-set. */
object OrdinaryDraft {
    private const val MAX_BYTES = 32000

    private inline fun <T> withKey(session: StoredSession, chat: Long, epoch: String, block: (ByteArray, String) -> T): T {
        val owner = requireNotNull(session.userId)
        require(owner > 0 && chat > 0)
        val keys = requireNotNull(session.decryptionKey(epoch))
        validateId(epoch)
        return keys.dhPrivateB64.bytes().useSecret { seed ->
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(HKDFParameters(seed, "niosmess-draft-v1:$epoch".encodeToByteArray(),
                "account:$owner".encodeToByteArray()))
            ByteArray(32).useSecret { key ->
                hkdf.generateBytes(key, 0, key.size)
                block(key, "niosmess-draft-v1:$owner:$chat:$epoch")
            }
        }
    }

    fun open(session: StoredSession, chat: Long, epoch: String, packet: String): String =
        withKey(session, chat, epoch) { key, aad ->
            OrdinaryWire.open(key, packet, aad, MAX_BYTES + 28).useSecret { it.decodeToString(throwOnInvalidSequence = true) }
        }

    fun seal(session: StoredSession, chat: Long, text: String): String {
        val current = requireNotNull(session.identity)
        check(current.registeredOnServer)
        return withKey(session, chat, current.epoch) { key, aad ->
            text.encodeToByteArray(throwOnInvalidSequence = true).useSecret {
                require(it.size <= MAX_BYTES)
                OrdinaryWire.seal(key, it, aad)
            }
        }
    }
}
