package ai.opencode.feature.system.updates

import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Reads this fork's newest GitHub Release: the API first, the website when the API rate-limits an
 * unauthenticated device.
 */
internal class GitHubReleases(
    private val http: OkHttpClient,
    private val apiLatest: String = UpdateConfig.API_LATEST,
    private val webLatest: String = UpdateConfig.WEB_LATEST,
    private val repo: String = UpdateConfig.REPO,
) {
    private class RateLimited : IOException("GitHub API rate limit")

    suspend fun latest(): UpdateRelease? = try {
        withContext(Dispatchers.IO) { fetchFromApi() }
    } catch (_: RateLimited) {
        withContext(Dispatchers.IO) { fetchFromWeb() }
    }

    private fun fetchFromApi(): UpdateRelease? {
        val request = Request.Builder().url(apiLatest)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", UpdateConfig.USER_AGENT)
            .build()
        val json = http.newCall(request).execute().use { response ->
            when (response.code) {
                404 -> return null
                403, 429 -> throw RateLimited()
                else -> {
                    if (!response.isSuccessful) throw IOException(localized(R.string.system_updates_error_http, response.code))
                    Json.parseToJsonElement(response.body?.string() ?: "{}").jsonObject
                }
            }
        }
        val version = json.string("tag_name")?.removePrefix("v")?.takeIf { it.isNotBlank() } ?: return null
        val assets = json["assets"] as? JsonArray ?: return null
        val apk = pickAsset(assets, version) ?: return null
        val name = apk.string("name") ?: return null
        val sumsUrl = assets.filterIsInstance<JsonObject>()
            .firstOrNull { it.string("name") == UpdateConfig.SUMS_NAME }
            ?.string("browser_download_url")
        val digest = apk.string("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        val sha = digest ?: sumsUrl?.let { url -> runCatching { downloadText(url) }.getOrNull()?.let { checksumFor(it, name) } }
        return UpdateRelease(
            version = version,
            notes = json.string("body")?.trim().orEmpty(),
            apkUrl = apk.string("browser_download_url") ?: return null,
            apkName = name,
            sha256 = sha?.lowercase(),
            sizeBytes = apk.string("size")?.toLongOrNull() ?: 0L,
            pageUrl = json.string("html_url").orEmpty(),
        )
    }

    private fun fetchFromWeb(): UpdateRelease? {
        val noRedirect = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val location = noRedirect.newCall(
            Request.Builder().url(webLatest).header("User-Agent", UpdateConfig.USER_AGENT).build(),
        ).execute().use { response ->
            if (response.code == 404) return null
            response.header("Location") ?: throw IOException(localized(R.string.system_updates_error_http, response.code))
        }
        val tag = location.substringAfterLast("/tag/", "").takeIf { it.isNotBlank() } ?: return null
        val version = tag.removePrefix("v")
        val base = "https://github.com/$repo/releases/download/$tag"
        val sums = runCatching { downloadText("$base/${UpdateConfig.SUMS_NAME}") }.getOrNull().orEmpty()
        val name = listOf(UpdateConfig.apkName(version), UpdateConfig.APK_FALLBACK_NAME)
            .firstOrNull { candidate -> checksumFor(sums, candidate) != null }
            ?: throw IOException(localized(R.string.system_updates_error_no_apk))
        val url = "$base/$name"
        val size = runCatching {
            http.newCall(Request.Builder().url(url).header("Range", "bytes=0-0").header("User-Agent", UpdateConfig.USER_AGENT).build()).execute()
                .use { response -> response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() }
        }.getOrNull() ?: 0L
        return UpdateRelease(
            version = version,
            notes = "",
            apkUrl = url,
            apkName = name,
            sha256 = checksumFor(sums, name),
            sizeBytes = size,
            pageUrl = "https://github.com/$repo/releases/tag/$tag",
        )
    }

    private fun pickAsset(assets: List<JsonElement>, version: String): JsonObject? {
        val objects = assets.filterIsInstance<JsonObject>()
        return objects.firstOrNull { it.string("name") == UpdateConfig.apkName(version) }
            ?: objects.firstOrNull { it.string("name") == UpdateConfig.APK_FALLBACK_NAME }
            ?: objects.firstOrNull {
                val name = it.string("name")
                name != null && name.startsWith("opencode-android") && name.endsWith(".apk")
            }
    }

    private fun downloadText(url: String): String =
        http.newCall(Request.Builder().url(url).header("User-Agent", UpdateConfig.USER_AGENT).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException(localized(R.string.system_updates_error_http, response.code))
            response.body?.string() ?: ""
        }

    private fun checksumFor(sums: String, name: String): String? =
        sums.lineSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .filter { it.size >= 2 }
            .firstOrNull { it.last().trimStart('*') == name }
            ?.first()
            ?.lowercase()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
