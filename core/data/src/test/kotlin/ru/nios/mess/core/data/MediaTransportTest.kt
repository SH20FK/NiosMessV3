package ru.nios.mess.core.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nios.mess.core.crypto.StoredSession
import java.io.IOException

class MediaTransportTest {
    private val session = MutableStateFlow(StoredSession(userId = 7L, messengerToken = "fixture"))
    private val fallback = mutableListOf<String>()

    private fun transport(
        status: Int = 200,
        response: (Request) -> ResponseBody = { "data".toResponseBody() },
    ): MediaTransport {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("POST", request.method)
            assertEquals("ni-os.ru", request.url.host)
            assertTrue(request.url.isHttps)
            assertEquals("Bearer fixture", request.header("Authorization"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(response(request))
                .header("Location", "https://example.org/other").build()
        }.build()
        return MediaTransport(http, { session.value }, session) { path ->
            fallback.add(path)
            "AQID"
        }
    }

    @Test fun supportsLegacyStoragePathsAndDropsQueries() {
        for (url in listOf(
            "https://ni-os.ru/api/media/media/1.jpg?token=ignored",
            "https://ni-os.ru:443/static/uploads/media/1.jpg", "/static/media/1.jpg",
            "media/1.jpg", "media\\1.jpg",
        )) assertEquals("media/1.jpg", MediaTransport.attachmentPath(url))
    }

    @Test fun rejectsForeignHostsAndTraversalBeforeSendingAnyRequest() {
        val transport = transport { error("Unexpected request") }
        for (url in listOf(
            "http://ni-os.ru/api/media/a", "https://ni-os.ru.evil.org/api/media/a",
            "https://ni-os.ru@example.org/a", "https://example.org@ni-os.ru/a",
            "https://ni-os.ru:444/api/media/a", "//evil.org/a", "file:///a",
            "https://ni-os.ru/api/media/../a", "media/%2e%2e/a", "media\\..\\a",
            "nios-stream://abc", "https://ni-os.ru/v1/blobs/abc",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { transport.download(7, url) }
            }
        }
        assertTrue(fallback.isEmpty())
    }

    @Test fun uploadReportsCompletionOnlyAfterReceivingAValidId() = runBlocking {
        val id = "a".repeat(32)
        val progress = mutableListOf<Float>()
        val transport = transport { request ->
            assertEquals("/api/files/upload", request.url.encodedPath)
            val wire = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertTrue(wire.contains("name=\"media_subtype\"\r\n"))
            assertTrue(wire.contains("\r\n\r\nvoice\r\n"))
            assertTrue(wire.contains("name=\"file\"; filename=\"note.m4a\""))
            assertFalse(wire.contains("private"))
            assertFalse(progress.contains(1f))
            """{"status":"success","upload_id":"$id"}""".toResponseBody()
        }
        val result = transport.upload(7, ByteArray(150_000), "/private/note.m4a", "voice") {
            progress.add(it)
        }
        assertEquals(id, result)
        assertEquals(0f, progress.first(), 0f)
        assertEquals(1f, progress.last(), 0f)
        assertTrue(progress.size > 2 && progress.zipWithNext().all { it.first < it.second })
    }

    @Test fun malformedUploadResponseNeverCompletes() {
        val transport = transport { """{"status":"success","upload_id":"bad"}""".toResponseBody() }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { transport.upload(7, byteArrayOf(1), "file.bin") { assertTrue(it < 1f) } }
        }
    }

    @Test fun authenticatedDownloadUsesCleanPathAndReturnsUnmodifiedBytes() = runBlocking {
        val transport = transport { request ->
            assertEquals("/api/files/download", request.url.encodedPath)
            val wire = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertEquals("""{"token":"fixture","file_path":"voice/1.bin"}""", wire)
            byteArrayOf(0, -1, 2).toResponseBody()
        }
        assertArrayEquals(byteArrayOf(0, -1, 2), transport.download(7, "/api/media/voice/1.bin"))
    }

    @Test fun onlyTransientDownloadErrorsUseWebSocket() {
        for (status in listOf(301, 307, 400, 401, 403, 404, 410)) {
            assertThrows(IOException::class.java) {
                runBlocking { transport(status).download(7, "media/a") }
            }
        }
        assertTrue(fallback.isEmpty())
        val bytes = runBlocking { transport(503).download(7, "media/a") }
        assertArrayEquals(byteArrayOf(1, 2, 3), bytes)
        assertEquals(listOf("media/a"), fallback)
    }

    @Test fun rejectsOversizeBodyBeforeReadingAndWithoutFallback() {
        val transport = transport {
            object : ResponseBody() {
                private val buffer = Buffer()
                override fun contentType() = null
                override fun contentLength() = Long.MAX_VALUE
                override fun source() = buffer
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { transport.download(7, "media/a") }
        }
        assertTrue(fallback.isEmpty())
    }

    @Test fun wrongOwnerAndSessionReplacementCancelTransfers() {
        val transport = transport {
            session.value = session.value.copy(messengerToken = "replacement")
            "private".toResponseBody()
        }
        for (owner in listOf(9L, 7L)) {
            assertThrows(CancellationException::class.java) {
                runBlocking { transport.download(owner, "media/a") { assertTrue(it < 1f) } }
            }
        }
        assertTrue(fallback.isEmpty())
    }
}
