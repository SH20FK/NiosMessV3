package ru.nios.mess.core.network

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ru.nios.mess.core.crypto.NiosCryptoEngine
import java.io.IOException

/**
 * 100% native HTTP client for Nios ID JSON API (`/id/api/v1/`) and silent PKCE
 * token exchange for `niosmess_native` (`redirect_uri = niosmess://oauth/callback`).
 * Never opens a browser or WebView.
 */
class NiosIdAuthClient(
    private val httpClient: OkHttpClient,
    private val baseUrl: String = "https://ni-os.ru",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val noRedirectClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun login(
        email: String,
        password: String,
        deviceName: String = "NiosMess V3 Android",
        totpCode: String = "",
        challengeId: String = "",
    ): LoginOutcome = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", email.trim())
            put("password", password)
            put("device_name", deviceName)
            if (totpCode.isNotBlank()) put("totp_code", totpCode.trim())
            if (challengeId.isNotBlank()) put("challenge_id", challengeId)
        }.toString().toRequestBody(jsonMediaType)

        val request = Request.Builder()
            .url("$baseUrl/id/api/v1/login")
            .post(body)
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val session = json.decodeFromString<NiosIdSessionResponse>(raw)
                    return@use LoginOutcome.Success(session)
                }
                val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val mfaRequired = parsed?.get("mfa_required")?.jsonPrimitive?.booleanOrNull == true
                val detail = parsed?.get("detail")?.jsonPrimitive?.contentOrNull
                    ?: parsed?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?: "Ошибка входа (${response.code})"
                if (mfaRequired) {
                    val chId = parsed?.get("challenge_id")?.jsonPrimitive?.contentOrNull.orEmpty()
                    LoginOutcome.MfaRequired(challengeId = chId, detail = detail)
                } else {
                    LoginOutcome.Error(detail)
                }
            }
        } catch (e: IOException) {
            LoginOutcome.Error("Нет подключения к серверу Nios ID")
        } catch (e: Exception) {
            LoginOutcome.Error(e.message ?: "Не удалось выполнить вход")
        }
    }

    suspend fun register(name: String, email: String, password: String): Result<NiosIdRegisterResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = buildJsonObject {
                    put("name", name.trim())
                    put("email", email.trim())
                    put("password", password)
                }.toString().toRequestBody(jsonMediaType)

                val request = Request.Builder()
                    .url("$baseUrl/id/api/v1/register")
                    .post(body)
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error(extractDetail(raw, "Ошибка регистрации (${response.code})"))
                    }
                    json.decodeFromString<NiosIdRegisterResponse>(raw)
                }
            }
        }

    suspend fun verifyEmail(email: String, code: String): Result<NiosIdAccountResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = buildJsonObject {
                    put("email", email.trim())
                    put("code", code.trim())
                }.toString().toRequestBody(jsonMediaType)

                val request = Request.Builder()
                    .url("$baseUrl/id/api/v1/verify-email")
                    .post(body)
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error(extractDetail(raw, "Неверный код подтверждения"))
                    }
                    json.decodeFromString<NiosIdAccountResponse>(raw)
                }
            }
        }

    suspend fun resendVerification(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("email", email.trim())
            }.toString().toRequestBody(jsonMediaType)

            val request = Request.Builder()
                .url("$baseUrl/id/api/v1/email/resend")
                .post(body)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error(extractDetail(response.body?.string().orEmpty(), "Не удалось отправить код"))
                }
            }
        }
    }

    suspend fun requestPasswordReset(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("email", email.trim())
            }.toString().toRequestBody(jsonMediaType)
            val request = Request.Builder()
                .url("$baseUrl/id/api/v1/password/request")
                .post(body)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error(extractDetail(response.body?.string().orEmpty(), "Не удалось запросить сброс"))
                }
            }
        }
    }

    suspend fun confirmPasswordReset(email: String, code: String, newPassword: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = buildJsonObject {
                    put("email", email.trim())
                    put("code", code.trim())
                    put("new_password", newPassword)
                }.toString().toRequestBody(jsonMediaType)
                val request = Request.Builder()
                    .url("$baseUrl/id/api/v1/password/reset")
                    .post(body)
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        error(extractDetail(response.body?.string().orEmpty(), "Не удалось сбросить пароль"))
                    }
                }
            }
        }

    /**
     * Silently exchanges a 30-day central Nios ID session token for a fresh
     * `nios_at_*` OAuth access token via PKCE S256 for `niosmess_native`.
     */
    suspend fun mintNativeOAuthAccessToken(centralSessionToken: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val pkce = NiosCryptoEngine.createPkcePair()
                val authorizeUrl = Uri.parse("$baseUrl/oauth/authorize").buildUpon()
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("client_id", NATIVE_CLIENT_ID)
                    .appendQueryParameter("redirect_uri", NATIVE_REDIRECT_URI)
                    .appendQueryParameter("scope", OAUTH_SCOPE)
                    .appendQueryParameter("state", pkce.state)
                    .appendQueryParameter("code_challenge", pkce.challengeS256)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .appendQueryParameter("nonce", pkce.nonce)
                    .build()
                    .toString()

                val getReq = Request.Builder()
                    .url(authorizeUrl)
                    .header("Authorization", "Bearer $centralSessionToken")
                    .get()
                    .build()

                val csrfToken = noRedirectClient.newCall(getReq).execute().use { response ->
                    if (response.code == 401 || response.code == 403) {
                        throw AuthSessionExpiredException("Сессия Nios ID истекла")
                    }
                    val html = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error("Ошибка OAuth authorize (${response.code})")
                    }
                    extractCsrfToken(html) ?: error("Не найден CSRF-токен согласия")
                }

                val approveBody = FormBody.Builder()
                    .add("response_type", "code")
                    .add("client_id", NATIVE_CLIENT_ID)
                    .add("redirect_uri", NATIVE_REDIRECT_URI)
                    .add("scope", OAUTH_SCOPE)
                    .add("state", pkce.state)
                    .add("code_challenge", pkce.challengeS256)
                    .add("code_challenge_method", "S256")
                    .add("nonce", pkce.nonce)
                    .add("csrf_token", csrfToken)
                    .add("decision", "approve")
                    .build()

                val postReq = Request.Builder()
                    .url("$baseUrl/oauth/authorize")
                    .header("Authorization", "Bearer $centralSessionToken")
                    .header("Accept", "application/json")
                    .post(approveBody)
                    .build()

                val authCode = noRedirectClient.newCall(postReq).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    val redirectUrl = if (response.isRedirect) {
                        response.header("Location")
                    } else if (response.isSuccessful) {
                        json.parseToJsonElement(raw).jsonObject["redirect_url"]?.jsonPrimitive?.contentOrNull
                    } else {
                        null
                    } ?: error("Не получен код авторизации (${response.code})")

                    val uri = Uri.parse(redirectUrl)
                    uri.getQueryParameter("error")?.let { err -> error("OAuth ошибка: $err") }
                    uri.getQueryParameter("code") ?: error("Отсутствует code в redirect_url")
                }

                val tokenBody = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("client_id", NATIVE_CLIENT_ID)
                    .add("code", authCode)
                    .add("redirect_uri", NATIVE_REDIRECT_URI)
                    .add("code_verifier", pkce.verifier)
                    .build()

                val tokenReq = Request.Builder()
                    .url("$baseUrl/oauth/token")
                    .post(tokenBody)
                    .build()

                httpClient.newCall(tokenReq).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error(extractDetail(raw, "Ошибка обмена OAuth-токена (${response.code})"))
                    }
                    json.parseToJsonElement(raw).jsonObject["access_token"]?.jsonPrimitive?.contentOrNull
                        ?: error("access_token отсутствует в ответе")
                }
            }
        }

    private fun extractDetail(raw: String, fallback: String): String {
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj["detail"]?.jsonPrimitive?.contentOrNull
                ?: obj["error_description"]?.jsonPrimitive?.contentOrNull
                ?: obj["description"]?.jsonPrimitive?.contentOrNull
                ?: fallback
        }.getOrDefault(fallback)
    }

    companion object {
        const val NATIVE_CLIENT_ID = "niosmess_native"
        const val NATIVE_REDIRECT_URI = "niosmess://oauth/callback"
        const val OAUTH_SCOPE = "openid profile email"

        internal fun extractCsrfToken(html: String): String? {
            val regex = Regex("""data-csrf-token="([^"]+)"""")
            return regex.find(html)?.groupValues?.getOrNull(1)
        }
    }
}

class AuthSessionExpiredException(message: String) : IOException(message)
