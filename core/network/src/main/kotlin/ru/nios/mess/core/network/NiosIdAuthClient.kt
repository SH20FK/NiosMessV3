package ru.nios.mess.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

@Serializable
class DeviceGrant(
    @SerialName("device_code") internal val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") private val uri: String = "",
    @SerialName("verification_uri_complete") private val complete: String? = null,
    @SerialName("expires_in") val expiresIn: Long,
    val interval: Long = 5,
) {
    val verificationUrl: String get() {
        val url = (complete?.takeIf { it.isNotBlank() } ?: uri).toHttpUrlOrNull()
        require(url != null && url.isHttps && url.host == "ni-os.ru" && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty())
        return url.toString()
    }
}

@Serializable
private class TokenResponse(
    @SerialName("access_token") val token: String? = null,
    val error: String? = null,
)

class SignInFailure(message: String) : Exception(message)

/** Nios ID device authorization. Only the public user code belongs in the UI. */
class NiosIdAuthClient(httpClient: OkHttpClient) {
    private val client = httpClient.newBuilder().followRedirects(false).build()
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun post(path: String, form: FormBody.Builder) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("https://ni-os.ru/oauth/$path")
            .header("Accept", "application/json")
            .post(form.add("client_id", "niosmess_native").build()).build()
        client.newCall(request).execute().use {
            if (it.code >= 500) throw IOException()
            it.code to it.body?.string().orEmpty()
        }
    }

    suspend fun requestCode(): DeviceGrant {
        val (status, body) = post("device/code", FormBody.Builder().add("scope", "openid profile email"))
        if (status !in 200..299) throw SignInFailure("Не удалось получить код. Попробуйте позже.")
        return json.decodeFromString<DeviceGrant>(body).also {
            require(it.userCode.isNotBlank() && it.deviceCode.isNotBlank() && it.expiresIn in 1..86400)
            it.verificationUrl
        }
    }

    suspend fun awaitToken(grant: DeviceGrant): String = withTimeout(grant.expiresIn * 1000) {
        var seconds = grant.interval.takeIf { it in 1..86400 } ?: 5
        var failures = 0
        var token: String? = null
        while (token == null) {
            delay(seconds * 1000)
            val (status, body) = try {
                post("token", FormBody.Builder()
                    .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                    .add("device_code", grant.deviceCode))
            } catch (e: IOException) {
                if (++failures > 4) throw e
                continue
            }
            failures = 0
            if (status == 429) {
                seconds += 5
                continue
            }
            val result = json.decodeFromString<TokenResponse>(body)
            when (result.error) {
                "authorization_pending" -> continue
                "slow_down" -> seconds += 5
                "expired_token" -> throw SignInFailure("Время истекло. Получите новый код.")
                "access_denied" -> throw SignInFailure("Вход отменён в Nios ID.")
                null -> {
                    require(status in 200..299 && !result.token.isNullOrBlank())
                    token = result.token
                }
                else -> throw SignInFailure("Nios ID не подтвердил вход. Попробуйте снова.")
            }
        }
        token
    }
}
