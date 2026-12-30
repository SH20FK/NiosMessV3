package ru.nios.mess.core.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSink
import ru.nios.mess.core.crypto.OrdinaryFileCrypto
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.network.NiosWsClient
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Ordinary chat attachments. Encryption and message acknowledgement belong to the caller. */
class MediaTransport internal constructor(
    http: OkHttpClient,
    private val session: suspend () -> StoredSession?,
    private val connectionChanges: Flow<*>,
    private val getFile: suspend (String) -> String?,
) {
    constructor(http: OkHttpClient, ws: NiosWsClient) : this(
        http, ws::getCurrentSession, ws.connectionState,
        { path ->
            val payload = buildJsonObject { put("file_path", path) }
            val response = ws.request("get_file", payload, timeoutMs = 60_000).getOrThrow()
            ((response as? JsonObject)?.get("data_base64") as? JsonPrimitive)?.contentOrNull
        },
    )

    private val client = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cache(null)
        .callTimeout(5, TimeUnit.MINUTES)
        .build()

    suspend fun upload(
        accountId: Long,
        bytes: ByteArray,
        fileName: String,
        mediaSubtype: String = "media",
        onProgress: (Float) -> Unit = {},
    ): String = transfer(accountId, onProgress) { token, progress ->
        require(bytes.isNotEmpty()) { "Файл пуст" }
        require(bytes.size <= WIRE_LIMIT) { TOO_LARGE }
        val name = fileName.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || it == '"' }.trim().takeLast(240)
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "file.bin"
        val subtype = if (mediaSubtype in setOf("voice", "circle")) mediaSubtype else "media"
        val file = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                var offset = 0
                while (offset < bytes.size) {
                    val count = minOf(CHUNK, bytes.size - offset)
                    progress(offset.toFloat() / bytes.size)
                    sink.write(bytes, offset, count)
                    offset += count
                }
            }
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("media_subtype", subtype)
            .addFormDataPart("file", name, file)
            .build()
        val reply = post("upload", token, body, CHUNK) {}
        val result = runCatching { Json.parseToJsonElement(reply.decodeToString()) as? JsonObject }.getOrNull()
        val id = result?.get("upload_id") as? JsonPrimitive
        check(result?.get("status") == JsonPrimitive("success") && id != null &&
            id.isString && UPLOAD_ID.matches(id.content)) { "Сервер не подтвердил загрузку файла" }
        id.content
    }

    suspend fun download(
        accountId: Long,
        mediaUrl: String,
        onProgress: (Float) -> Unit = {},
    ): ByteArray = transfer(accountId, onProgress) { token, progress ->
        val path = attachmentPath(mediaUrl)
        val body = buildJsonObject {
            put("token", token)
            put("file_path", path)
        }.toString().toRequestBody("application/json".toMediaType())
        try {
            post("download", token, body, WIRE_LIMIT, progress)
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (e is SSLException || e is HttpFailure && !e.temporary) throw e
            requireOwner(accountId, token)
            val encoded = getFile(path)
            currentCoroutineContext().ensureActive()
            requireOwner(accountId, token)
            check(!encoded.isNullOrEmpty()) { "Сервер не вернул файл" }
            require(encoded.length <= ((WIRE_LIMIT + 2) / 3) * 4) { TOO_LARGE }
            val bytes = try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                error("Получены повреждённые данные файла")
            }
            require(bytes.size <= WIRE_LIMIT) { TOO_LARGE }
            bytes
        }
    }

    private suspend fun requireOwner(accountId: Long, expectedToken: String? = null): String {
        val current = session()
        val token = current?.messengerToken
        if (current?.userId != accountId || token.isNullOrBlank() ||
            expectedToken != null && token != expectedToken
        ) throw CancellationException("Сеанс изменился")
        return token
    }

    private suspend fun <T> transfer(
        accountId: Long,
        onProgress: (Float) -> Unit,
        block: suspend (String, (Float) -> Unit) -> T,
    ): T = withContext(Dispatchers.IO) {
        val token = requireOwner(accountId)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            connectionChanges.collect {
                try {
                    requireOwner(accountId, token)
                } catch (e: CancellationException) {
                    this@withContext.cancel(e)
                }
            }
        }
        try {
            ensureActive()
            onProgress(0f)
            var lastPercent = 0
            val result = block(token) { fraction ->
                ensureActive()
                val percent = (fraction * 100).toInt().coerceAtMost(99)
                if (percent > lastPercent) {
                    lastPercent = percent
                    onProgress(percent / 100f)
                }
            }
            ensureActive()
            requireOwner(accountId, token)
            onProgress(1f)
            result
        } finally {
            watcher.cancel()
        }
    }

    // Keep the response inside the cancellation handler until its last byte has been read.
    private suspend fun post(
        action: String,
        token: String,
        body: RequestBody,
        limit: Int,
        progress: (Float) -> Unit,
    ): ByteArray = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url("https://ni-os.ru/api/files/$action")
            .header("Authorization", "Bearer $token")
            .header("Cache-Control", "no-store")
            .post(body).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        continuation.resumeWith(runCatching {
            call.execute().use { response ->
                if (response.code != 200) throw HttpFailure(response.code)
                checkNotNull(response.body) { "Сервер не вернул файл" }.readBounded(limit, progress)
            }
        })
    }

    private fun ResponseBody.readBounded(limit: Int, progress: (Float) -> Unit): ByteArray {
        val length = contentLength()
        require(length <= limit) { TOO_LARGE }
        check(length != 0L) { "Сервер не вернул файл" }
        val source = source()
        if (length > 0) {
            // Write directly to the result to avoid keeping two full copies of a large file.
            val bytes = ByteArray(length.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val count = source.read(bytes, offset, minOf(CHUNK, bytes.size - offset))
                if (count < 0) throw IOException("Файл загружен не полностью")
                offset += count
                progress(offset.toFloat() / bytes.size)
            }
            check(source.exhausted()) { "Неверный размер файла" }
            return bytes
        }
        val buffer = Buffer()
        while (source.read(buffer, minOf(CHUNK.toLong(), limit + 1L - buffer.size)) != -1L) {
            require(buffer.size <= limit) { TOO_LARGE }
        }
        check(buffer.size > 0) { "Сервер не вернул файл" }
        return buffer.readByteArray()
    }

    private class HttpFailure(code: Int) : IOException(when (code) {
        401 -> "Сеанс истёк. Войдите снова"
        403, 404, 410 -> "Файл недоступен"
        413 -> TOO_LARGE
        429 -> "Слишком много запросов. Повторите позже"
        else -> "Не удалось передать файл (HTTP $code)"
    }) {
        val temporary = code == 408 || code == 429 || code in 500..599
    }

    companion object {
        const val MAX_FILE_BYTES = 16 * 1024 * 1024
        private const val CHUNK = 64 * 1024
        private const val WIRE_LIMIT = MAX_FILE_BYTES + OrdinaryFileCrypto.OVERHEAD
        private const val TOO_LARGE = "Файл больше 16 МиБ"
        private val UPLOAD_ID = Regex("[a-f0-9]{32}")
        private val SEGMENT = Regex("[A-Za-z0-9_.-]{1,255}")
        private const val INVALID_PATH = "Некорректный адрес вложения"

        /** Only a relative storage path ever leaves here. The HTTP destination is fixed. */
        internal fun attachmentPath(mediaUrl: String): String {
            val value = mediaUrl.trim().substringBefore('?').substringBefore('#')
            require(value.length in 1..2048 && !value.startsWith("//")) { INVALID_PATH }
            val path = if (':' in value) {
                val uri = runCatching { URI(value) }.getOrNull()
                require(uri != null && uri.scheme.equals("https", ignoreCase = true) &&
                    uri.rawAuthority?.lowercase() in setOf("ni-os.ru", "ni-os.ru:443")
                ) { INVALID_PATH }
                uri.rawPath
            } else value.replace('\\', '/')
            val relative = path.removePrefix("/")
            val clean = when {
                relative.startsWith("api/media/") -> relative.removePrefix("api/media/")
                relative.startsWith("static/uploads/") -> relative.removePrefix("static/uploads/")
                relative.startsWith("static/") -> relative.removePrefix("static/")
                else -> relative
            }
            require(!clean.startsWith("v1/blobs/") && clean.split('/').all {
                it != "." && it != ".." && SEGMENT.matches(it)
            }) { INVALID_PATH }
            return clean
        }
    }
}
