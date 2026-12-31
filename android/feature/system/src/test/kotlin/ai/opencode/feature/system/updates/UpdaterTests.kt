package ai.opencode.feature.system.updates

import ai.opencode.core.testing.TestIsolationRule
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException

/** The updater's GitHub release lookup (API + website fallback), version order and APK checksum. */
class UpdaterTests {
    @get:Rule val isolation = TestIsolationRule()

    private val api = "https://api.github.test/repos/v-b7/opencode-mobile/releases/latest"
    private val web = "https://github.test/v-b7/opencode-mobile/releases/latest"
    private val repo = "v-b7/opencode-mobile"

    private fun releases(handler: (Request) -> Response) = GitHubReleases(
        http = OkHttpClient.Builder().addInterceptor { chain -> handler(chain.request()) }.build(),
        apiLatest = api,
        webLatest = web,
        repo = repo,
    )

    private fun reply(request: Request, code: Int, body: String = "", headers: Map<String, String> = emptyMap()): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Status $code")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun releaseJson(digest: String?): String = buildString {
        append("""{"tag_name":"v0.9.20.2","body":"  Fixes things  ","html_url":"https://github.com/$repo/releases/tag/v0.9.20.2","assets":[""")
        append("""{"name":"opencode-android-0.9.20.2.apk","browser_download_url":"https://github.com/$repo/releases/download/v0.9.20.2/opencode-android-0.9.20.2.apk","size":123456""")
        if (digest != null) append(""","digest":"$digest"""")
        append("""},{"name":"SHA256SUMS.txt","browser_download_url":"https://github.com/$repo/releases/download/v0.9.20.2/SHA256SUMS.txt"}]}""")
    }

    @Test fun newerVersionComparesEachNumber() {
        assertTrue(isNewerVersion("0.9.20.2", "0.9.20.1"))
        assertTrue(isNewerVersion("0.10.0.1", "0.9.99.99"))
        assertTrue(isNewerVersion("1.0.0.1", "0.9.20.1"))
        assertTrue(isNewerVersion("0.9.20.2", "0.9.20.1-debug"))
        assertFalse(isNewerVersion("0.9.20.1", "0.9.20.1"))
        assertFalse(isNewerVersion("0.9.20.1", "0.9.20.2"))
        assertFalse(isNewerVersion("0.9.20.1", "0.9.20.1-debug"))
    }

    @Test fun apiReleaseUsesTheAssetDigest() = runTest {
        val releases = releases { request ->
            assertEquals(api, request.url.toString())
            reply(request, 200, releaseJson("sha256:ABCDEF0123"))
        }
        val release = releases.latest()!!
        assertEquals("0.9.20.2", release.version)
        assertEquals("Fixes things", release.notes)
        assertEquals("opencode-android-0.9.20.2.apk", release.apkName)
        assertEquals("https://github.com/$repo/releases/download/v0.9.20.2/opencode-android-0.9.20.2.apk", release.apkUrl)
        assertEquals("abcdef0123", release.sha256)
        assertEquals(123456L, release.sizeBytes)
        assertEquals("https://github.com/$repo/releases/tag/v0.9.20.2", release.pageUrl)
    }

    @Test fun apiReleaseFallsBackToChecksumFile() = runTest {
        val releases = releases { request ->
            when {
                request.url.toString() == api -> reply(request, 200, releaseJson(digest = null))
                request.url.toString().endsWith("/SHA256SUMS.txt") -> reply(request, 200, "ABCDEF0123  opencode-android-0.9.20.2.apk\n")
                else -> error("Unexpected ${request.url}")
            }
        }
        assertEquals("abcdef0123", releases.latest()!!.sha256)
    }

    @Test fun apiNotFoundMeansNoReleases() = runTest {
        assertNull(releases { request -> reply(request, 404, """{"message":"Not Found"}""") }.latest())
    }

    @Test fun rateLimitedApiFallsBackToWebsite() = runTest {
        val tag = "v0.9.21.1"
        val sumsUrl = "https://github.com/$repo/releases/download/$tag/SHA256SUMS.txt"
        val apkUrl = "https://github.com/$repo/releases/download/$tag/opencode-android-0.9.21.1.apk"
        val releases = releases { request ->
            when (request.url.toString()) {
                api -> reply(request, 403, """{"message":"API rate limit exceeded"}""")
                web -> reply(request, 302, headers = mapOf("Location" to "https://github.com/$repo/releases/tag/$tag"))
                sumsUrl -> reply(request, 200, "0011AABB  opencode-android-0.9.21.1.apk\n")
                apkUrl -> reply(request, 206, "x", mapOf("Content-Range" to "bytes 0-0/54321"))
                else -> error("Unexpected ${request.url}")
            }
        }
        val release = releases.latest()!!
        assertEquals("0.9.21.1", release.version)
        assertEquals("opencode-android-0.9.21.1.apk", release.apkName)
        assertEquals(apkUrl, release.apkUrl)
        assertEquals("0011aabb", release.sha256)
        assertEquals(54321L, release.sizeBytes)
        assertEquals("https://github.com/$repo/releases/tag/$tag", release.pageUrl)
        assertTrue(release.notes.isEmpty())
    }

    @Test fun websiteFallbackWithoutMatchingApkFails() = runTest {
        val releases = releases { request ->
            when (request.url.toString()) {
                api -> reply(request, 429)
                web -> reply(request, 302, headers = mapOf("Location" to "https://github.com/$repo/releases/tag/v0.9.21.1"))
                else -> reply(request, 404)
            }
        }
        var failed = false
        try {
            releases.latest()
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test fun apkSha256HashesTheWholeFile() {
        val file = File.createTempFile("update", ".apk")
        try {
            file.writeBytes("abc".toByteArray())
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", UpdateApk.sha256(file))
        } finally {
            file.delete()
        }
    }
}
