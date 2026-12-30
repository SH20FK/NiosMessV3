package ru.nios.mess.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class UpdateDownloadTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cachedReleaseDoesNotBlockManualOrScheduledRefresh() {
        assertTrue(shouldCheck(true, 1, true, 4, 2))
        assertTrue(shouldCheck(false, CHECK_INTERVAL, true, 4, 2))
        assertFalse(shouldCheck(false, CHECK_INTERVAL - 1, true, 4, 2))
        assertTrue(shouldCheck(false, 1, false, 4, 2))
        assertFalse(shouldCheck(false, 1, false, 2, 2))
    }

    @Test fun cancellationStopsBlockedHttpCallAndCleansPartial() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = AtomicBoolean()
        val http = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            started.complete(Unit)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            stopped.set(chain.call().isCanceled())
            throw IOException("Stopped")
        }.build()
        val release = Update("v3.0.1", 3, ReleaseAsset("NiosMess-3.apk", 3,
            browser_download_url = "https://github.com/test.apk"))
        val apk = File(temp.root, "NiosMess.apk")
        val job = launch {
            try {
                receiveApk(apk) { GitHubReleases(http).download(release, it) {} }
            } catch (e: IOException) {
                ensureActive()
                throw e
            }
        }
        withTimeout(5000) { started.await() }
        job.cancelAndJoin()
        assertTrue(stopped.get())
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun lateVerificationAfterCancelCannotPublishAndRetrySucceeds() = runBlocking {
        val apk = File(temp.root, "NiosMess.apk")
        val verified = CompletableDeferred<Unit>()
        val finish = java.util.concurrent.CountDownLatch(1)
        val first = launch {
            receiveApk(apk) {
                it.writeText("first")
                verified.complete(Unit)
                finish.await(3, TimeUnit.SECONDS)
            }
            fail("Cancelled download became ready")
        }
        withTimeout(5000) { verified.await() }
        first.cancel()
        finish.countDown()
        first.join()
        assertTrue(temp.root.listFiles()!!.isEmpty())
        receiveApk(apk) { it.writeText("retry") }
        assertEquals("retry", apk.readText())
    }
}
