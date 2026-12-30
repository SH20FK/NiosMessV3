package ru.nios.mess.core.data

import android.app.Activity
import android.content.Context
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException

data class SavedCredentials(val email: String, val password: String)

/**
 * Wraps AndroidX Credential Manager for native password save and autofill.
 * Gracefully returns null/false when no credential provider is available.
 */
class CredentialHelper(private val context: Context) {
    private val manager = CredentialManager.create(context)

    suspend fun getSavedPassword(activity: Activity): SavedCredentials? {
        return try {
            val request = GetCredentialRequest(listOf(GetPasswordOption()))
            val result = manager.getCredential(activity, request)
            val cred = result.credential as? PasswordCredential ?: return null
            SavedCredentials(email = cred.id, password = cred.password)
        } catch (_: GetCredentialException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun savePassword(activity: Activity, email: String, password: String): Boolean {
        return try {
            val request = CreatePasswordRequest(id = email, password = password)
            manager.createCredential(activity, request)
            true
        } catch (_: CreateCredentialException) {
            false
        } catch (_: Exception) {
            false
        }
    }
}
