package ru.nios.mess.core.crypto

import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Flutter E2eeFileCrypto format. A 12-byte nonce, AES-256-GCM ciphertext and 16-byte tag, no AAD. */
object OrdinaryFileCrypto {
    private const val NONCE = 12
    private const val TAG = 16
    const val OVERHEAD = NONCE + TAG
    private const val CHUNK = 64 * 1024
    private val random = SecureRandom()

    fun generateKey(): String = OrdinaryWire.secret().useSecret { it.b64() }

    fun encrypt(plain: ByteArray, fileKey: String): ByteArray = fileKey.bytes().useSecret { key ->
        require(plain.size <= Int.MAX_VALUE - OVERHEAD)
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, nonce))
        ByteArray(plain.size + OVERHEAD).also { blob ->
            nonce.copyInto(blob)
            check(cipher.doFinal(plain, 0, plain.size, blob, NONCE) == plain.size + TAG)
        }
    }

    fun decrypt(blob: ByteArray, fileKey: String): ByteArray = fileKey.bytes().useSecret { key ->
        require(blob.size >= OVERHEAD)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, blob, 0, NONCE))
        cipher.doFinal(blob, NONCE, blob.size - NONCE)
    }

    /** Use a fresh output path under app-private storage. */
    fun encryptFile(plain: File, output: File, fileKey: String) = transform(plain, output, fileKey, true)

    /** The destination is published only after the entire file authenticates. */
    fun decryptFile(blob: File, output: File, fileKey: String) = transform(blob, output, fileKey, false)

    // Some Android JCA providers buffer the whole file for GCM. Use bounded buffers and a
    // private temporary file, since streaming GCM yields plaintext before verifying the tag.
    private fun transform(source: File, output: File, fileKey: String, encrypt: Boolean) {
        require(source.isFile && !output.exists())
        val length = source.length()
        require(encrypt || length >= OVERHEAD)
        val partial = File.createTempFile(".nios-", ".partial", output.absoluteFile.parentFile)
        try {
            DataInputStream(source.inputStream()).use { input ->
                partial.outputStream().use { sink ->
                    val nonce = ByteArray(NONCE)
                    if (encrypt) {
                        random.nextBytes(nonce)
                        sink.write(nonce)
                    } else {
                        input.readFully(nonce)
                    }
                    val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
                    fileKey.bytes().useSecret { key ->
                        cipher.init(encrypt, AEADParameters(KeyParameter(key), TAG * 8, nonce))
                    }
                    var remaining = if (encrypt) length else length - NONCE
                    ByteArray(CHUNK).useSecret { buffer ->
                        ByteArray(CHUNK + 2 * TAG).useSecret { result ->
                            while (remaining > 0) {
                                val count = minOf(remaining, CHUNK.toLong()).toInt()
                                input.readFully(buffer, 0, count)
                                sink.write(result, 0, cipher.processBytes(buffer, 0, count, result, 0))
                                remaining -= count
                            }
                            check(input.read() == -1)
                            sink.write(result, 0, cipher.doFinal(result, 0))
                        }
                    }
                }
            }
            Files.move(partial.toPath(), output.toPath())
        } finally {
            Files.deleteIfExists(partial.toPath())
        }
    }
}
