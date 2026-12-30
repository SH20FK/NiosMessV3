package ru.nios.mess.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal const val CHECK_INTERVAL = 6 * 3600_000L

internal fun shouldCheck(
    manual: Boolean, elapsed: Long, known: Boolean, available: Int, installed: Int,
): Boolean = manual || elapsed !in 0 until CHECK_INTERVAL || (!known && available > installed)

internal suspend fun receiveApk(apk: File, downloadAndVerify: suspend (File) -> Unit) {
    var promoted = false
    try {
        withContext(Dispatchers.IO) {
            val directory = requireNotNull(apk.parentFile)
            require(directory.isDirectory || directory.mkdirs())
            val partial = File.createTempFile("download-", ".apk", directory)
            try {
                downloadAndVerify(partial)
                ensureActive()
                require(partial.renameTo(apk))
                promoted = true
            } finally {
                if (!promoted) partial.delete()
            }
        }
    } catch (failure: Exception) {
        // Cancellation can also win while returning the verified result to the UI thread.
        if (promoted) withContext(NonCancellable + Dispatchers.IO) { apk.delete() }
        throw failure
    }
}
