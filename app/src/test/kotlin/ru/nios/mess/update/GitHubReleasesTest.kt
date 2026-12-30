package ru.nios.mess.update

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class GitHubReleasesTest {
    private val hash = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val asset = ReleaseAsset("NiosMess-30001.apk", 3, hash,
        "https://github.com/SH20FK/NiosMessV3/releases/download/v3.0.1/NiosMess-30001.apk")
    private val release = GithubRelease("v3.0.1", false, false, listOf(asset))

    @Test fun onlyNewStableVersions() {
        val decoded = Json.decodeFromString<GithubRelease>("""{
            "tag_name":"v3.0.1","draft":false,"prerelease":false,
            "assets":[{"name":"NiosMess-30001.apk","size":3,"digest":"$hash",
            "browser_download_url":"${asset.browser_download_url}"}]}""")
        assertEquals(30001, decoded.newerThan(2)?.code)
        assertNull(decoded.newerThan(30001))
        assertNull(decoded.newerThan(30002))
        assertNull(release.copy(draft = true).newerThan(2))
        assertNull(release.copy(prerelease = true).newerThan(2))
    }

    @Test fun rejectsWrongOriginMissingDigestAndOversizedApk() {
        for (invalid in listOf(asset.copy(digest = null), asset.copy(size = 999999999),
            asset.copy(browser_download_url = asset.browser_download_url.replace("github.com", "github.com.example.org")))) {
            assertThrows(IllegalArgumentException::class.java) {
                release.copy(assets = listOf(invalid)).newerThan(2)
            }
        }
    }

    @Test fun requiresCorrectLengthAndDigest() {
        fun copy(data: String) = runBlocking {
            val result = ByteArrayOutputStream()
            copyVerified(asset, data.byteInputStream(), result) {}
            result.toString("UTF-8")
        }
        assertEquals("abc", copy("abc"))
        for (bad in listOf("ab", "bad", "abcde")) {
            assertThrows(IllegalArgumentException::class.java) { copy(bad) }
        }
    }
}
