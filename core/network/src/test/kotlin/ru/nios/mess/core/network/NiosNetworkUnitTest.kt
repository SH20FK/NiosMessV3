package ru.nios.mess.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertThrows
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class NiosNetworkUnitTest {

    @Test
    fun deviceAuthorizationUsesNativeGrant() = runBlocking {
        var requests = 0
        val client = NiosIdAuthClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val form = request.body as FormBody
            val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
            assertEquals("niosmess_native", fields["client_id"])
            val body = when (requests++) {
                0 -> {
                    assertEquals("/oauth/device/code", request.url.encodedPath)
                    assertEquals("openid profile email", fields["scope"])
                    """{"device_code":"private","user_code":"ABCD","verification_uri_complete":"https://ni-os.ru/id","interval":1,"expires_in":30}"""
                }
                1 -> """{"error":"authorization_pending"}"""
                else -> {
                    assertEquals("/oauth/token", request.url.encodedPath)
                    assertEquals("private", fields["device_code"])
                    assertEquals("urn:ietf:params:oauth:grant-type:device_code", fields["grant_type"])
                    """{"access_token":"nios_at_example"}"""
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (requests == 2) 400 else 200).message("fixture").body(body.toResponseBody()).build()
        }.build())
        val grant = client.requestCode()
        assertEquals("ABCD", grant.userCode)
        val token = client.awaitToken(grant)
        assertEquals("nios_at_example", token)
        assertEquals("\"nios_at_example\"", NiosWsClient.loginPayload(token)["oauth_access_token"].toString())
    }

    @Test
    fun rejectsForeignVerificationPages() {
        for (url in listOf("http://ni-os.ru", "https://ni-os.ru.example.org", "intent://id")) {
            assertThrows(IllegalArgumentException::class.java) {
                DeviceGrant("private", "public", url, expiresIn = 600).verificationUrl
            }
        }
    }

    @Test
    fun expiresBeforePollingWhenCodeLifetimeIsShorterThanInterval() {
        val auth = NiosIdAuthClient(OkHttpClient.Builder().addInterceptor {
            throw AssertionError("Expired grant must not be sent")
        }.build())
        assertThrows(kotlinx.coroutines.TimeoutCancellationException::class.java) {
            runBlocking { auth.awaitToken(DeviceGrant("private", "public", expiresIn = 1, interval = 5)) }
        }
    }

    @Test
    fun detectsExpiredSessionErrors() {
        assertTrue(NiosWsClient.isSessionExpiredError("Session expired. Please log in again."))
        assertTrue(NiosWsClient.isSessionExpiredError("Session not found. Please log in again."))
        assertTrue(NiosWsClient.isSessionExpiredError("Unauthorized"))
        assertTrue(NiosWsClient.isSessionExpiredError("NiosID session is invalid or expired"))
        assertFalse(NiosWsClient.isSessionExpiredError("Rate limit exceeded"))
        assertFalse(NiosWsClient.isSessionExpiredError(null))
    }
}
