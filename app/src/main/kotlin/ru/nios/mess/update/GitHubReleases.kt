package ru.nios.mess.update

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

private const val REPO = "SH20FK/NiosMessV3"
private const val MAX_BYTES = 256L * 1024 * 1024
private val digestFormat = Regex("sha256:[0-9a-f]{64}")
private val apkName = Regex("""NiosMess-([1-9][0-9]{0,8})\.apk""")
private val releaseFormat = Regex("""v[0-9]+\.[0-9]+\.[0-9]+""")
private val hosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

@Serializable
internal data class ReleaseAsset(
    val name: String,
    val size: Long,
    val digest: String? = null,
    val browser_download_url: String,
)

@Serializable
internal data class GithubRelease(
    val tag_name: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
) {
    fun newerThan(installed: Int): Update? {
        if (draft || prerelease) return null
        require(tag_name.matches(releaseFormat))
        val apk = assets.single { apkName.matches(it.name) }
        val code = requireNotNull(apkName.matchEntire(apk.name)).groupValues[1].toInt()
        if (code <= installed) return null
        require(apk.size in 1..MAX_BYTES)
        require(apk.digest?.matches(digestFormat) == true)
        val expected = "https://github.com/$REPO/releases/download/$tag_name/${apk.name}"
        require(apk.browser_download_url == expected)
        return Update(tag_name, code, apk)
    }
}

internal data class Update(val tag: String, val code: Int, val apk: ReleaseAsset)

internal class GitHubReleases(
    private val http: OkHttpClient = OkHttpClient.Builder().followRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build(),
) {
    init {
        require(!http.followRedirects)
    }
    private val json = Json { ignoreUnknownKeys = true }

    fun latest(installed: Int): Update? {
        val request = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        return http.newCall(request).execute().use { response ->
            if (response.code == 404) return null // No public releases yet.
            if (!response.isSuccessful) throw IOException("GitHub ${response.code}")
            val body = checkNotNull(response.body)
            require(body.contentLength() <= 2_000_000)
            json.decodeFromString<GithubRelease>(body.string()).newerThan(installed)
        }
    }

    suspend fun download(update: Update, file: File, progress: (Int) -> Unit) {
        var request = Request.Builder().url(update.apk.browser_download_url).build()
        repeat(5) {
            require(allowed(request.url))
            http.newCall(request).useResponse { response ->
                if (response.isRedirect) {
                    val target = request.url.resolve(checkNotNull(response.header("Location")))
                    request = Request.Builder().url(checkNotNull(target)).build()
                } else {
                    if (response.code != 200) throw IOException("GitHub ${response.code}")
                    val body = checkNotNull(response.body)
                    require(body.contentLength() == -1L || body.contentLength() == update.apk.size)
                    file.outputStream().buffered().use { output ->
                        copyVerified(update.apk, body.byteStream(), output, progress)
                    }
                    return
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun allowed(url: HttpUrl) = url.isHttps && url.host in hosts && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty()
}

private suspend inline fun Call.useResponse(block: (Response) -> Unit) {
    coroutineContext.ensureActive()
    // A child without work completes immediately on cancellation, including during blocking reads.
    val connection = Job(coroutineContext.job)
    connection.invokeOnCompletion { if (it != null) cancel() }
    try {
        execute().use(block)
    } finally {
        connection.complete()
    }
}

internal suspend fun copyVerified(
    asset: ReleaseAsset, input: InputStream, output: OutputStream?, progress: (Int) -> Unit,
) {
    require(asset.size in 1..MAX_BYTES)
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    var last = -1
    while (true) {
        coroutineContext.ensureActive()
        val count = input.read(buffer)
        coroutineContext.ensureActive()
        if (count < 0) break
        total += count
        require(total <= asset.size)
        digest.update(buffer, 0, count)
        output?.write(buffer, 0, count)
        val percent = (total * 100 / asset.size).toInt()
        if (percent != last) {
            last = percent
            progress(percent)
        }
    }
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    require(total == asset.size && "sha256:$actual" == asset.digest)
}
