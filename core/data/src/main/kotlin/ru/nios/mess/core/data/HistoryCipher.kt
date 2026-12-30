package ru.nios.mess.core.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The database version determines the format. Never guess from a user-controlled prefix. */
internal class HistoryCipher(private val key: SecretKey) {
    companion object {
        private const val NONCE = 12
        private const val TAG_BITS = 128
        private const val WRAPPING_CONTEXT = "nios.history.key.v1"

        fun random(): HistoryCipher {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return fromBytes(bytes)
        }

        private fun fromBytes(bytes: ByteArray): HistoryCipher = try {
            require(bytes.size == 32)
            HistoryCipher(SecretKeySpec(bytes, "AES"))
        } finally {
            bytes.fill(0)
        }

        fun unwrap(master: SecretKey, wrapped: ByteArray): HistoryCipher =
            fromBytes(decrypt(master, WRAPPING_CONTEXT, wrapped))

        private fun encrypt(key: SecretKey, context: String, data: ByteArray): ByteArray = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(context.encodeToByteArray())
            val iv = cipher.iv
            check(iv.size == NONCE)
            iv + cipher.doFinal(data)
        } finally {
            data.fill(0)
        }

        private fun decrypt(key: SecretKey, context: String, data: ByteArray): ByteArray {
            require(data.size >= NONCE + TAG_BITS / 8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, 0, NONCE))
            cipher.updateAAD(context.encodeToByteArray())
            return cipher.doFinal(data, NONCE, data.size - NONCE)
        }
    }

    fun wrap(master: SecretKey): ByteArray = encrypt(master, WRAPPING_CONTEXT, key.encoded)

    private fun seal(context: String, value: String): String =
        Base64.getEncoder().encodeToString(encrypt(key, context, value.encodeToByteArray()))

    private fun open(context: String, value: String): String {
        val bytes = decrypt(key, context, Base64.getDecoder().decode(value))
        return try {
            bytes.decodeToString()
        } finally {
            bytes.fill(0)
        }
    }

    fun sealPreview(id: Long, value: String) = seal("chat:$id:preview", value)

    fun storeChat(chat: ChatEntity) =
        chat.copy(lastMessagePreview = sealPreview(chat.id, chat.lastMessagePreview))

    fun readChat(chat: ChatEntity) = chat.copy(
        lastMessagePreview = legacyDisplayText(open("chat:${chat.id}:preview", chat.lastMessagePreview)),
    )

    data class Fields(val text: String, val attachment: String?, val mediaUrl: String?)

    fun sealFields(chatId: Long, id: Long, text: String, attachment: String?, mediaUrl: String?): Fields {
        val row = "message:$chatId:$id"
        return Fields(
            seal("$row:text", text),
            attachment?.let { seal("$row:attachment", it) },
            mediaUrl?.let { seal("$row:mediaUrl", it) },
        )
    }

    fun storeMessage(message: MessageEntity): MessageEntity = with(message) {
        if (isDeleted) return copy(text = "", attachment = null, mediaUrl = null)
        val fields = sealFields(chatId, id, text, attachment, mediaUrl)
        copy(text = fields.text, attachment = fields.attachment, mediaUrl = fields.mediaUrl)
    }

    fun readMessage(message: MessageEntity): MessageEntity = with(message) {
        if (isDeleted) return copy(text = "", attachment = null, mediaUrl = null)
        val row = "message:$chatId:$id"
        copy(
            text = legacyDisplayText(open("$row:text", text)),
            attachment = attachment?.let { open("$row:attachment", it) },
            mediaUrl = mediaUrl?.let { open("$row:mediaUrl", it) },
        )
    }
}
