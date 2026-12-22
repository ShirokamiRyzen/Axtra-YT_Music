package io.github.axtraplugins.ryzumi.ytmusic.update

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases for newer versions of the YT Music plugin.
 */
object PluginUpdateChecker {
    const val OWNER = "ShirokamiRyzen"
    const val REPO = "Axtra-YT_Music"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    const val PLUGIN_PAGE_URL = "https://axtramp.app/en/plugins/shirokamiryzen/ytmusic"

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val htmlUrl: String,
        val apkDownloadUrl: String?,
        val notes: String?,
    )

    private val defaultHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    @Throws(IOException::class)
    fun fetchLatestRelease(http: OkHttpClient = defaultHttp): ReleaseInfo? {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Axtra-YT-Music-Plugin")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub API HTTP ${response.code}")
            }
            val raw = response.body?.string().orEmpty()
            val json = try {
                JSONObject(raw)
            } catch (e: Exception) {
                throw IOException("Invalid JSON from GitHub Releases API", e)
            }
            return parseLatestRelease(json)
        }
    }

    fun parseLatestRelease(json: JSONObject): ReleaseInfo? {
        if (json.optBoolean("draft", false)) return null
        val tagName = json.optString("tag_name").trim().takeIf { it.isNotEmpty() } ?: return null
        val versionName = tagName.removePrefix("v").removePrefix("V").trim()
        if (versionName.isEmpty()) return null
        val htmlUrl = json.optString("html_url").trim()
            .ifBlank { "https://github.com/$OWNER/$REPO/releases/tag/$tagName" }
        var apkDownloadUrl: String? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name").trim()
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkDownloadUrl = asset.optString("browser_download_url").trim()
                        .takeIf { it.isNotEmpty() }
                    if (apkDownloadUrl != null) break
                }
            }
        }
        val notes = json.optString("body").trim().takeIf { it.isNotEmpty() }
        return ReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            htmlUrl = htmlUrl,
            apkDownloadUrl = apkDownloadUrl,
            notes = notes,
        )
    }

    fun isNewerVersion(currentVersion: String, candidateVersion: String): Boolean {
        val current = parseSemver(currentVersion) ?: return false
        val candidate = parseSemver(candidateVersion) ?: return false
        val maxLen = maxOf(current.core.size, candidate.core.size)
        for (i in 0 until maxLen) {
            val c = current.core.getOrElse(i) { 0 }
            val k = candidate.core.getOrElse(i) { 0 }
            if (k != c) return k > c
        }
        return current.isPrerelease && !candidate.isPrerelease
    }

    private data class ParsedVersion(val core: List<Int>, val isPrerelease: Boolean)

    private fun parseSemver(raw: String): ParsedVersion? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val coreStr = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val isPrerelease = dashIdx >= 0
        val parts = coreStr.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.isEmpty()) return null
        return ParsedVersion(core = parts, isPrerelease = isPrerelease)
    }
}
