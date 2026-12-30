package ru.nios.mess.ui.chats

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.nios.mess.core.data.MediaTransport.Companion.MAX_FILE_BYTES
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

internal class AttachmentInput(
    val bytes: ByteArray,
    val name: String,
    val mime: String?,
    val kind: String = "media",
    val seconds: Long? = null,
)

internal class AttachmentTooLarge : Exception()
internal class EmptyAttachment : Exception()

internal fun attachmentDisplayName(raw: String?): String =
    raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        .filterNot { it.isISOControl() || it == '"' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        .trim().trim('.').takeLast(180).ifBlank { "Вложение" }

// Providers can omit the size, or return different data when the stream is opened.
internal suspend fun InputStream.readAttachmentBytes(): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer, 0, minOf(buffer.size, MAX_FILE_BYTES - result.size() + 1))
        if (count < 0) break
        if (count == 0) throw java.io.IOException()
        if (count > MAX_FILE_BYTES - result.size()) throw AttachmentTooLarge()
        result.write(buffer, 0, count)
    }
    if (result.size() == 0) throw EmptyAttachment()
    return result.toByteArray()
}

internal suspend fun ContentResolver.readChatFile(uri: Uri): AttachmentInput = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val name = attachmentDisplayName(query(uri, columns, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val size = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (size >= 0 && !cursor.isNull(size) && cursor.getLong(size) > MAX_FILE_BYTES) throw AttachmentTooLarge()
        cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
    })
    val mime = getType(uri)?.lowercase()?.takeIf { it.matches(Regex("""[\w.+-]+/[\w.+-]+""")) && it.length <= 120 }
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    val bytes = checkNotNull(openInputStream(uri)).use { it.readAttachmentBytes() }
    AttachmentInput(bytes, name, mime)
}

internal fun Context.canRecordVoice() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Suppress("DEPRECATION")
internal suspend fun recordChatVoice(
    context: Context,
    stop: CompletableDeferred<Unit>,
    onStart: (Long) -> Unit,
): AttachmentInput = withContext(Dispatchers.IO) {
    check(context.canRecordVoice())
    val temp = File.createTempFile("voice-", ".m4a", context.cacheDir)
    try {
        RandomAccessFile(temp, "rw").use { file ->
            // Keep only the open descriptor. Even a process death leaves no voice file behind.
            check(temp.delete())
            val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            val started: Long
            try {
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioSamplingRate(44100)
                recorder.setAudioEncodingBitRate(96000)
                recorder.setMaxFileSize(MAX_FILE_BYTES.toLong())
                recorder.setOutputFile(file.fd)
                recorder.setOnInfoListener { _, event, _ ->
                    if (event == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                        stop.completeExceptionally(AttachmentTooLarge())
                    }
                }
                recorder.setOnErrorListener { _, _, _ -> stop.completeExceptionally(java.io.IOException()) }
                recorder.prepare()
                currentCoroutineContext().ensureActive()
                stop.ensureActive()
                recorder.start()
                started = SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main.immediate) { onStart(started) }
                stop.await()
                currentCoroutineContext().ensureActive()
                recorder.stop()
            } finally {
                recorder.release()
            }
            val length = file.length()
            if (length > MAX_FILE_BYTES) throw AttachmentTooLarge()
            if (length <= 0) throw EmptyAttachment()
            file.seek(0)
            val bytes = ByteArray(length.toInt())
            file.readFully(bytes)
            val duration = ((SystemClock.elapsedRealtime() - started) / 1000).coerceAtLeast(1)
            AttachmentInput(bytes, "voice-" + System.currentTimeMillis() + ".m4a", "audio/mp4", "voice", duration)
        }
    } finally {
        if (temp.exists()) temp.delete()
    }
}
