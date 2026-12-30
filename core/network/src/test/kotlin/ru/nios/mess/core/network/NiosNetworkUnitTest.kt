package ru.nios.mess.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NiosNetworkUnitTest {

    @Test
    fun extractsCsrfTokenFromConsentHtml() {
        val html = """
            <div id="consent" data-client-id="niosmess_native" data-csrf-token="abc123def456" data-scope="openid"></div>
        """.trimIndent()
        assertEquals("abc123def456", NiosIdAuthClient.extractCsrfToken(html))
    }

    @Test
    fun detectsExpiredSessionErrors() {
        assertTrue(NiosWsClient.isSessionExpiredError("Session expired. Please log in again."))
        assertTrue(NiosWsClient.isSessionExpiredError("Session not found. Please log in again."))
        assertTrue(NiosWsClient.isSessionExpiredError("Unauthorized"))
        assertFalse(NiosWsClient.isSessionExpiredError("Rate limit exceeded"))
        assertFalse(NiosWsClient.isSessionExpiredError(null))
    }
}
