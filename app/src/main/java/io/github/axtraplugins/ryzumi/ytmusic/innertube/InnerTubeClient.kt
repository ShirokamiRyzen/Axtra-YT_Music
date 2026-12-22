package io.github.axtraplugins.ryzumi.ytmusic.innertube

import io.github.axtraplugins.ryzumi.ytmusic.config.YtMusicConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Lightweight InnerTube HTTP client using OkHttp + Android's built-in org.json.
 *
 * Uses short timeouts so calls stay well within Axtra MP's 15 s (stream/song/link)
 * and 30 s (search/list/artist/similar) limits.
 */
class InnerTubeClient(
    private val config: YtMusicConfig,
    private val http: OkHttpClient = defaultApiClient(),
    private val plainProbeHttp: OkHttpClient = defaultProbeClient(),
) {
    @Volatile
    private var cachedCatalogVisitorData: String? = null

    @Volatile
    private var cachedAnonymousVisitorData: String? = null

    @Volatile
    private var lastCookieHash: Int? = null

    fun clearSession() {
        cachedCatalogVisitorData = null
        cachedAnonymousVisitorData = null
        lastCookieHash = null
    }

    fun resetAnonymousVisitorData() {
        cachedAnonymousVisitorData = null
    }

    @Throws(IOException::class)
    fun accountMenu(): JSONObject {
        val body = JSONObject().apply {
            put("deviceTheme", "DEVICE_THEME_SUPPORTED")
            put("userInterfaceTheme", "USER_INTERFACE_THEME_DARK")
        }
        return post(
            endpoint = "account/account_menu",
            client = YouTubeClient.WEB_REMIX,
            body = body,
            useCookies = true,
        )
    }

    @Throws(IOException::class)
    fun search(query: String, params: String? = null): JSONObject {
        val body = JSONObject().apply {
            put("query", query)
            if (!params.isNullOrBlank()) put("params", params)
        }
        return post(
            endpoint = "search",
            client = YouTubeClient.WEB_REMIX,
            body = body,
            useCookies = true,
        )
    }

    @Throws(IOException::class)
    fun browse(
        browseId: String? = null,
        continuation: String? = null,
        params: String? = null,
        client: YouTubeClient = YouTubeClient.WEB_REMIX,
    ): JSONObject {
        val body = JSONObject().apply {
            if (!browseId.isNullOrBlank()) put("browseId", browseId)
            if (!params.isNullOrBlank()) put("params", params)
        }
        val querySuffix = if (!continuation.isNullOrBlank()) {
            "?ctoken=$continuation&continuation=$continuation&type=next&prettyPrint=false"
        } else {
            "?prettyPrint=false"
        }
        return post(
            endpoint = "browse",
            client = client,
            body = body,
            useCookies = client.supportsCookies,
            querySuffix = querySuffix,
        )
    }

    @Throws(IOException::class)
    fun next(
        videoId: String? = null,
        playlistId: String? = null,
        params: String? = null,
        continuation: String? = null,
        client: YouTubeClient = YouTubeClient.WEB_REMIX,
    ): JSONObject {
        val body = JSONObject().apply {
            if (!videoId.isNullOrBlank()) put("videoId", videoId)
            if (!playlistId.isNullOrBlank()) put("playlistId", playlistId)
            if (!params.isNullOrBlank()) put("params", params)
            if (!continuation.isNullOrBlank()) put("continuation", continuation)
            put("isAudioOnly", true)
            put("enablePersistentPlaylistPanel", true)
        }
        return post(
            endpoint = "next",
            client = client,
            body = body,
            useCookies = client.supportsCookies,
        )
    }

    @Throws(IOException::class)
    fun player(
        videoId: String,
        client: YouTubeClient,
        playlistId: String? = null,
    ): JSONObject {
        val body = JSONObject().apply {
            put("videoId", videoId)
            if (!playlistId.isNullOrBlank()) put("playlistId", playlistId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        return post(
            endpoint = "player",
            client = client,
            body = body,
            useCookies = client.supportsCookies,
        )
    }

    /**
     * Fetches fresh anonymous visitorData from YouTube Music's sw.js_data endpoint
     * for non-cookie stream clients (`VISIONOS`, `ANDROID_VR`, `IOS`, `TVHTML5_SIMPLY`).
     * Kept isolated from `WEB_REMIX` / `ANDROID_MUSIC` (which may carry cookies or mobile tokens
     * that cause `VISIONOS` HTTP 400 and `ANDROID_VR` 403/bot-check rejections).
     */
    fun ensureVisitorData(): String? {
        cachedAnonymousVisitorData?.takeIf { it.isNotBlank() }?.let { return it }
        val request = Request.Builder()
            .url("https://music.youtube.com/sw.js_data")
            .header("User-Agent", YouTubeClient.WEB_REMIX.userAgent)
            .header("Accept-Language", "${config.languageCode},en;q=0.9")
            .get()
            .build()
        return runCatching {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string()?.removePrefix(")]}'") ?: return@use null
                val root = JSONArray(raw)
                // sw.js_data format: [0][2][0][0][13] holds the visitorData string
                val rawVd = root.optJSONArray(0)
                    ?.optJSONArray(2)
                    ?.optJSONArray(0)
                    ?.optJSONArray(0)
                    ?.optString(13)
                    ?.takeIf { it.isNotBlank() }
                val vd = rawVd?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                if (vd != null) cachedAnonymousVisitorData = vd
                vd
            }
        }.getOrNull()
    }

    /**
     * Probes a resolved stream URL using a completely plain HTTP client (no custom User-Agent,
     * Origin, or Referer) at a byte offset past YouTube's ~1 MB unchecked prefix (matching
     * ArchiveTune's GvsPoTokenVerifier). YouTube's GVS returns 206 for bytes 0-1 even on streams
     * that reject playback with 403 past 1 MB or on full GET.
     */
    fun probePlainRange(url: String, contentLength: Long = -1L): Int =
        probeRange(url, contentLength, emptyMap())

    fun probeRange(
        url: String,
        contentLength: Long = -1L,
        headers: Map<String, String> = emptyMap(),
    ): Int {
        val probeOffset = when {
            contentLength > UNCHECKED_PREFIX_BYTES -> contentLength - 1L
            contentLength in 1L..UNCHECKED_PREFIX_BYTES -> contentLength - 1L
            else -> UNCHECKED_PREFIX_BYTES
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$probeOffset-$probeOffset")
            .get()
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        return try {
            plainProbeHttp.newCall(reqBuilder.build()).execute().use { it.code }
        } catch (_: IOException) {
            -1
        }
    }

    /**
     * Probes an HLS manifest URL to verify it is reachable, valid M3U8, and not DRM-locked.
     */
    fun probeHlsManifest(url: String, headers: Map<String, String> = emptyMap()): Boolean {
        val reqBuilder = Request.Builder()
            .url(url)
            .get()
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        return try {
            plainProbeHttp.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use false
                val body = response.body?.string().orEmpty()
                if (!body.contains("#EXTM3U")) return@use false
                if (body.contains("#EXT-X-KEY", ignoreCase = true)) return@use false
                true
            }
        } catch (_: IOException) {
            false
        }
    }

    @Throws(IOException::class)
    private fun post(
        endpoint: String,
        client: YouTubeClient,
        body: JSONObject,
        useCookies: Boolean,
        querySuffix: String = "?prettyPrint=false",
    ): JSONObject {
        val rawCookie = if (useCookies && client.supportsCookies) config.cookie else null
        val activeCookie = rawCookie?.let(::sanitizeCookieHeader)?.takeIf { it.isNotEmpty() }
        val cookieHash = activeCookie?.hashCode()
        if (useCookies && client.supportsCookies && cookieHash != lastCookieHash) {
            cachedCatalogVisitorData = null
            lastCookieHash = cookieHash
        }
        val isAnonymousStreamClient = !client.supportsCookies
        val visitorData = if (isAnonymousStreamClient) {
            cachedAnonymousVisitorData
        } else {
            cachedCatalogVisitorData
        }
        body.put(
            "context",
            client.buildContextJson(
                hl = config.languageCode,
                gl = config.countryCode,
                visitorData = visitorData,
            ),
        )

        val url = "${client.apiBaseUrl}$endpoint$querySuffix"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", client.userAgent)
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", client.clientId)
            .header("X-YouTube-Client-Version", client.clientVersion)
            .header("Accept-Language", "${config.languageCode},en;q=0.9")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))

        client.origin?.let {
            reqBuilder.header("Origin", it)
            reqBuilder.header("X-Origin", it)
        }
        client.referer?.let { reqBuilder.header("Referer", it) }
        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        if (!activeCookie.isNullOrBlank()) {
            reqBuilder.header("Cookie", activeCookie)
            reqBuilder.header("X-Goog-AuthUser", "0")
            val origin = client.origin ?: "https://music.youtube.com"
            buildSapisidAuthHeader(activeCookie, origin)?.let { auth ->
                reqBuilder.header("Authorization", auth)
            }
        }

        http.newCall(reqBuilder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("YouTube Music HTTP ${response.code} on $endpoint")
            }
            val json = try {
                JSONObject(raw)
            } catch (e: Exception) {
                throw IOException("Invalid JSON from YouTube Music on $endpoint", e)
            }
            json.optJSONObject("responseContext")
                ?.optString("visitorData")
                ?.takeIf { it.isNotBlank() }
                ?.let { vd ->
                    if (!isAnonymousStreamClient && client == YouTubeClient.WEB_REMIX) {
                        cachedCatalogVisitorData = vd
                        if (activeCookie.isNullOrBlank()) {
                            cachedAnonymousVisitorData = vd
                        }
                    }
                }
            return json
        }
    }

    companion object {
        private const val UNCHECKED_PREFIX_BYTES = 1_000_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultApiClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun defaultProbeClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        internal fun hasRequiredAuthCookie(cookie: String): Boolean {
            val keys = cookie.split(';')
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx > 0) part.substring(0, idx).trim() else null
                }
                .toSet()
            val hasSapisid = "__Secure-3PAPISID" in keys || "SAPISID" in keys || "__Secure-1PAPISID" in keys
            val hasSession = "__Secure-3PSID" in keys || "__Secure-1PSID" in keys || "SID" in keys
            return hasSapisid && hasSession
        }

        internal fun sanitizeCookieHeader(raw: String): String {
            val withoutPrefix = raw.trim().replaceFirst(Regex("(?i)^cookie\\s*:\\s*"), "")
            return withoutPrefix
                .replace("\r\n", ";")
                .replace('\r', ';')
                .replace('\n', ';')
                .split(';')
                .mapNotNull { part ->
                    val cleaned = part.filter { it in '\u0020'..'\u007E' }.trim()
                    val eqIdx = cleaned.indexOf('=')
                    if (eqIdx <= 0) return@mapNotNull null
                    val name = cleaned.substring(0, eqIdx).trim()
                    val value = cleaned.substring(eqIdx + 1).trim()
                    if (name.isEmpty()) null else "$name=$value"
                }
                .joinToString("; ")
        }

        internal fun buildSapisidAuthHeader(cookie: String, origin: String): String? {
            val cookies = cookie.split(';')
                .map { it.trim() }
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx > 0) part.substring(0, idx).trim() to part.substring(idx + 1).trim() else null
                }.toMap()
            val sapisid = cookies["__Secure-3PAPISID"]
                ?: cookies["SAPISID"]
                ?: cookies["__Secure-1PAPISID"]
                ?: return null
            val timestamp = System.currentTimeMillis() / 1000L
            val digest = MessageDigest.getInstance("SHA-1")
                .digest("$timestamp $sapisid $origin".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return "SAPISIDHASH ${timestamp}_$digest"
        }
    }
}
