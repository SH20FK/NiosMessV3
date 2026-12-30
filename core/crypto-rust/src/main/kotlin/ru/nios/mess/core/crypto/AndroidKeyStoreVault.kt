package ru.nios.mess.core.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.niosVaultDataStore by preferencesDataStore(name = "nios_secure_vault")

@Serializable
data class StoredIdentityKeys(
    val epoch: String,
    val dhPrivateB64: String,
    val dhPublicB64: String,
    val edSeedB64: String,
    val edPublicB64: String,
    val backupKeyB64: String,
    val backupB64: String,
    val registerSignatureB64: String,
    val registeredOnServer: Boolean = false,
)

@Serializable
data class StoredSession(
    val messengerToken: String? = null,
    val userId: Long? = null,
    val niosId: String? = null,
    val username: String? = null,
    val displayName: String? = null,
    val email: String? = null,
    val identity: StoredIdentityKeys? = null,
)

@Serializable
data class PendingMessage(
    val chatId: Long,
    val text: String,
    val replyTo: Long?,
    val id: String = java.util.UUID.randomUUID().toString(),
    val failed: Boolean = false,
)

@Serializable
internal data class StoredOutbox(val owner: Long, val messages: List<PendingMessage>)

@Serializable
data class ChatDraft(val text: String, val replyId: Long? = null, val excerpt: String? = null)

@Serializable
internal data class StoredDrafts(val owner: Long, val chats: Map<Long, ChatDraft>)

class AndroidKeyStoreVault(private val context: Context) {

    private val keyAlias = "nios_master_vault_v3"
    private val outboxKey = stringPreferencesKey("encrypted_outbox_v1")
    private val draftsKey = stringPreferencesKey("encrypted_drafts_v1")
    private val payloadKey = stringPreferencesKey("encrypted_session_v3")
    private val json = Json { ignoreUnknownKeys = true }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    suspend fun saveSession(session: StoredSession) = withContext(Dispatchers.IO) {
        write(payloadKey, json.encodeToString(session).encodeToByteArray())
    }

    /** A pairing response arriving after logout must never recreate or replace the session. */
    suspend fun updateIdentity(expected: StoredSession, identity: StoredIdentityKeys) = withContext(Dispatchers.IO) {
        require(expected.userId != null && !expected.messengerToken.isNullOrBlank())
        val updated = expected.copy(identity = identity)
        write(payloadKey, json.encodeToString(updated).encodeToByteArray(), expected)
        updated
    }

    suspend fun saveOutbox(owner: Long, messages: List<PendingMessage>) = withContext(Dispatchers.IO) {
        if (messages.isEmpty()) clearOutbox()
        else write(outboxKey, json.encodeToString(StoredOutbox(owner, messages)).encodeToByteArray())
    }

    suspend fun saveDrafts(owner: Long, drafts: Map<Long, ChatDraft>) = withContext(Dispatchers.IO) {
        if (drafts.isEmpty()) clearDrafts()
        else write(draftsKey, json.encodeToString(StoredDrafts(owner, drafts)).encodeToByteArray())
    }

    suspend fun loadDrafts(owner: Long): Map<Long, ChatDraft> = withContext(Dispatchers.IO) {
        read<StoredDrafts>(draftsKey)?.takeIf { it.owner == owner }?.chats.orEmpty()
    }

    suspend fun clearDrafts() {
        context.niosVaultDataStore.edit { it.remove(draftsKey) }
    }

    suspend fun clearOutbox() {
        context.niosVaultDataStore.edit { it.remove(outboxKey) }
    }

    suspend fun loadOutbox(owner: Long): List<PendingMessage> = withContext(Dispatchers.IO) {
        // A lost response is ambiguous. Never automatically replay after a process restart.
        read<StoredOutbox>(outboxKey)?.takeIf { it.owner == owner }?.messages.orEmpty()
            .map { it.copy(failed = true) }
    }

    private suspend fun write(
        key: Preferences.Key<String>,
        plaintext: ByteArray,
        expected: StoredSession? = null,
    ) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)
            val packed = ByteArray(1 + iv.size + ciphertext.size)
            packed[0] = iv.size.toByte()
            iv.copyInto(packed, 1)
            ciphertext.copyInto(packed, 1 + iv.size)
            val encoded = Base64.encodeToString(packed, Base64.NO_WRAP)
            packed.fill(0)
            ciphertext.fill(0)
            context.niosVaultDataStore.edit { prefs ->
                if (expected != null) {
                    check(prefs[payloadKey]?.let { decrypt<StoredSession>(it) } == expected)
                }
                prefs[key] = encoded
            }
        } finally {
            plaintext.fill(0)
        }
    }

    suspend fun loadSession(): StoredSession? = withContext(Dispatchers.IO) { read<StoredSession>(payloadKey) }

    private suspend inline fun <reified T> read(key: Preferences.Key<String>): T? {
        val encoded = context.niosVaultDataStore.data.map { it[key] }.first() ?: return null
        return decrypt<T>(encoded)
    }

    private inline fun <reified T> decrypt(encoded: String): T? {
        val packed = try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (packed.size < 1 + 12 + 16) {
            packed.fill(0)
            return null
        }
        val ivLen = packed[0].toInt() and 0xFF
        if (ivLen != 12 || packed.size <= 1 + ivLen + 16) {
            packed.fill(0)
            return null
        }
        val iv = packed.copyOfRange(1, 1 + ivLen)
        val ciphertext = packed.copyOfRange(1 + ivLen, packed.size)
        var plaintext: ByteArray? = null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            plaintext = cipher.doFinal(ciphertext)
            json.decodeFromString<T>(plaintext.decodeToString())
        } catch (_: Exception) {
            null
        } finally {
            packed.fill(0)
            iv.fill(0)
            ciphertext.fill(0)
            plaintext?.fill(0)
        }
    }

    suspend fun clearSession() {
        context.niosVaultDataStore.edit { prefs ->
            prefs.remove(payloadKey)
            prefs.remove(outboxKey)
            prefs.remove(draftsKey)
        }
    }
}
