package io.github.axtraplugins.ryzumi.ytmusic.stream

import frb.axtra.network.NetStream
import frb.axtra.network.NetUnavailable
import frb.axtra.network.NetVideo
import io.github.axtraplugins.ryzumi.ytmusic.config.AudioQuality
import io.github.axtraplugins.ryzumi.ytmusic.config.StreamClientPreference
import io.github.axtraplugins.ryzumi.ytmusic.config.YtMusicConfig
import io.github.axtraplugins.ryzumi.ytmusic.innertube.InnerTubeClient
import io.github.axtraplugins.ryzumi.ytmusic.innertube.YouTubeClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves direct, plain-HTTP range-readable YouTube Music audio streams for Axtra MP.
 *
 * Uses ArchiveTune's multi-client fallback strategy (ANDROID_VR, VISIONOS, IOS, TVHTML5_SIMPLY),
 * last-successful-client stickiness, failed-client backoff, preview filtering, and a plain HTTP
 * `Range: bytes=0-1` probe to verify that Axtra MP can play and seek the returned URL without
 * any custom headers.
 */
class YtMusicStreamResolver(
    private val client: InnerTubeClient,
    private val config: YtMusicConfig,
) {
    private data class CachedStream(
        val stream: NetStream,
        val expiresAtMs: Long,
    )

    internal data class AudioFormatCandidate(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val fullMimeType: String,
        val bitrate: Int,
        val contentLength: Long,
        val approxDurationMs: Long?,
    )

    internal data class VideoFormatCandidate(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val fullMimeType: String,
        val height: Int,
        val bitrate: Int,
        val contentLength: Long,
        val approxDurationMs: Long?,
    )

    private val streamCache = ConcurrentHashMap<String, CachedStream>()
    private val failedClientsUntil = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastSuccessfulClientKey: String? = null

    fun clearCache() {
        streamCache.clear()
        failedClientsUntil.clear()
        lastSuccessfulClientKey = null
    }

    @Throws(IOException::class)
    fun resolve(videoId: String): NetStream {
        val quality = config.audioQuality
        val streamCachePolicy = currentCachePolicy()
        val allowNonMusic = config.allowNonMusic
        val cacheKey = "$videoId:${quality.name}:${streamCachePolicy.name}:$allowNonMusic"
        getCached(cacheKey)?.let { return it }

        client.ensureVisitorData()

        val startedAt = System.currentTimeMillis()
        val orderedClients = buildClientOrder(config.streamClient)
        val nonBlocked = orderedClients.filterNot { isTemporarilyBlocked(videoId, it.key) }
        val clientsToTry = nonBlocked.ifEmpty { orderedClients }

        val errors = mutableListOf<String>()
        val unavailableReasons = mutableListOf<Pair<NetUnavailable.Reason, String>>()

        for (ytClient in clientsToTry) {
            if (System.currentTimeMillis() - startedAt > MAX_RESOLVE_BUDGET_MS) {
                errors += "timeout budget reached before ${ytClient.key}"
                break
            }

            val response = try {
                client.player(videoId = videoId, client = ytClient)
            } catch (e: IOException) {
                if (e.message?.contains("HTTP 400") == true) {
                    client.resetAnonymousVisitorData()
                }
                if (e.message?.contains("HTTP 429") == true || e.message?.contains("Too Many Requests", ignoreCase = true) == true) {
                    unavailableReasons += NetUnavailable.Reason.BUSY to "YouTube Music is temporarily rate-limiting requests"
                }
                markClientFailed(videoId, ytClient.key)
                errors += "${ytClient.key}: ${e.message}"
                continue
            }

            val playability = response.optJSONObject("playabilityStatus")
            val status = playability?.optString("status").orEmpty()
            if (status != "OK") {
                val reason = extractPlayabilityReason(playability, status)
                classifyPlayabilityFailure(status, reason)?.let { mapped ->
                    unavailableReasons += mapped to reason
                }
                markClientFailed(videoId, ytClient.key)
                errors += "${ytClient.key}: $reason"
                continue
            }

            val videoDetails = response.optJSONObject("videoDetails")
            if (!allowNonMusic && videoDetails != null) {
                val isLive = videoDetails.optBoolean("isLive", false)
                val musicVideoType = videoDetails.optString("musicVideoType")
                if (isLive || musicVideoType == "MUSIC_VIDEO_TYPE_UGC") {
                    throw NetUnavailable(
                        NetUnavailable.Reason.OTHER,
                        "Non-music YouTube video playback is disabled in plugin settings",
                    )
                }
            }

            val expectedDurationMs = videoDetails
                ?.optString("lengthSeconds")
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
                ?.times(1000L)

            val streamingData = response.optJSONObject("streamingData")
            if (streamingData == null) {
                markClientFailed(videoId, ytClient.key)
                errors += "${ytClient.key}: missing streamingData"
                continue
            }

            val apiExpireSec = streamingData.optString("expiresInSeconds").toLongOrNull()
                ?: streamingData.optLong("expiresInSeconds", -1L).takeIf { it > 0 }
            val loudnessLufs = extractLoudnessLufs(response)
            val candidates = extractAudioCandidates(streamingData, expectedDurationMs, quality)

            for (candidate in candidates.take(MAX_FORMATS_TO_PROBE)) {
                if (System.currentTimeMillis() - startedAt > MAX_RESOLVE_BUDGET_MS) break

                val plainStatus = client.probePlainRange(candidate.url, candidate.contentLength)
                val acceptedHeaders: Map<String, String>? = when {
                    plainStatus in 200..299 -> emptyMap()
                    else -> {
                        val uaHeaders = mapOf("User-Agent" to ytClient.userAgent)
                        val headeredStatus = client.probeRange(candidate.url, candidate.contentLength, uaHeaders)
                        if (headeredStatus in 200..299) uaHeaders else null
                    }
                }
                if (acceptedHeaders != null) {
                    val expiresInSec = resolveExpireSeconds(apiExpireSec, candidate.url)
                    val netStream = NetStream(
                        uri = candidate.url,
                        mimeType = candidate.mimeType,
                        bitrate = candidate.bitrate,
                        contentLength = candidate.contentLength,
                        expiresInSec = expiresInSec,
                        headers = acceptedHeaders,
                        loudnessLufs = loudnessLufs,
                        format = NetStream.Format.FILE,
                        cache = streamCachePolicy,
                    )
                    lastSuccessfulClientKey = ytClient.key
                    putCached(cacheKey, netStream, expiresInSec)
                    return netStream
                }
            }

            // Fallback to HLS manifest when direct adaptiveFormats are unavailable or rejected
            val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.startsWith("https://") }
            if (hlsUrl != null && System.currentTimeMillis() - startedAt <= MAX_RESOLVE_BUDGET_MS) {
                val hlsHeaders: Map<String, String>? = when {
                    client.probeHlsManifest(hlsUrl) -> emptyMap()
                    else -> {
                        val uaHeaders = mapOf("User-Agent" to ytClient.userAgent)
                        if (client.probeHlsManifest(hlsUrl, uaHeaders)) uaHeaders else null
                    }
                }
                if (hlsHeaders != null) {
                    val expiresInSec = resolveExpireSeconds(apiExpireSec, hlsUrl)
                    val netStream = NetStream(
                        uri = hlsUrl,
                        mimeType = "application/vnd.apple.mpegurl",
                        bitrate = 0,
                        contentLength = -1L,
                        expiresInSec = expiresInSec,
                        headers = hlsHeaders,
                        loudnessLufs = loudnessLufs,
                        format = NetStream.Format.HLS,
                        cache = streamCachePolicy,
                    )
                    lastSuccessfulClientKey = ytClient.key
                    putCached(cacheKey, netStream, expiresInSec)
                    return netStream
                }
            }

            markClientFailed(videoId, ytClient.key)
            errors += if (candidates.isEmpty()) {
                "${ytClient.key}: no playable audio or HLS formats"
            } else {
                "${ytClient.key}: stream probe rejected"
            }
        }

        selectBestUnavailable(unavailableReasons)?.let { (reason, message) ->
            throw NetUnavailable(reason, message)
        }

        throw IOException(
            "Unable to resolve playable audio stream for $videoId (${errors.joinToString("; ")})",
        )
    }

    internal fun buildClientOrder(preference: StreamClientPreference): List<YouTubeClient> {
        val preferred: YouTubeClient? = when (preference) {
            StreamClientPreference.AUTO -> null
            StreamClientPreference.ANDROID_VR -> YouTubeClient.ANDROID_VR_1_65_10
            StreamClientPreference.VISIONOS -> YouTubeClient.VISIONOS
            StreamClientPreference.IOS -> YouTubeClient.IOS
        }
        val sticky = lastSuccessfulClientKey?.let { key ->
            YouTubeClient.DEFAULT_STREAM_CLIENTS.find { it.key == key }
        }
        return buildList {
            preferred?.let { add(it) }
            sticky?.takeIf { it != preferred }?.let { add(it) }
            addAll(YouTubeClient.DEFAULT_STREAM_CLIENTS)
        }.distinctBy { it.key }
    }

    internal fun extractAudioCandidates(
        streamingData: JSONObject,
        expectedDurationMs: Long?,
        quality: AudioQuality,
    ): List<AudioFormatCandidate> {
        val adaptive = streamingData.optJSONArray("adaptiveFormats") ?: return emptyList()
        val formats = mutableListOf<AudioFormatCandidate>()

        for (i in 0 until adaptive.length()) {
            val obj = adaptive.optJSONObject(i) ?: continue
            val rawUrl = obj.optString("url").takeIf { it.startsWith("https://") } ?: continue
            val fullMime = obj.optString("mimeType")
            if (!fullMime.startsWith("audio/", ignoreCase = true)) continue

            // Skip multi-track non-default dubbed audio if present and clearly marked non-default
            val audioTrack = obj.optJSONObject("audioTrack")
            if (audioTrack != null && audioTrack.has("audioIsDefault") && !audioTrack.optBoolean("audioIsDefault", true)) {
                continue
            }

            val approxDurationMs = obj.optString("approxDurationMs").toLongOrNull()
                ?: obj.optLong("approxDurationMs", -1L).takeIf { it > 0 }

            if (isLikelyPreview(approxDurationMs, expectedDurationMs)) continue

            val baseMime = fullMime.substringBefore(';').trim().lowercase()
            val bitrate = obj.optInt("averageBitrate").takeIf { it > 0 }
                ?: obj.optInt("bitrate", 0)
            val contentLength = obj.optString("contentLength").toLongOrNull()
                ?: obj.optLong("contentLength", -1L)
            val itag = obj.optInt("itag", 0)

            formats += AudioFormatCandidate(
                itag = itag,
                url = rawUrl,
                mimeType = baseMime,
                fullMimeType = fullMime,
                bitrate = bitrate,
                contentLength = contentLength,
                approxDurationMs = approxDurationMs,
            )
        }

        return when (quality) {
            AudioQuality.LOW -> formats.sortedWith(
                compareBy<AudioFormatCandidate> { it.bitrate <= 0 }
                    .thenBy { it.bitrate }
                    .thenByDescending { it.mimeType == "audio/mp4" },
            )
            AudioQuality.AUTO, AudioQuality.HIGH -> formats.sortedWith(
                compareByDescending<AudioFormatCandidate> { it.bitrate }
                    .thenByDescending { it.mimeType == "audio/webm" || it.itag == 251 }
                    .thenByDescending { it.mimeType == "audio/mp4" || it.itag == 140 },
            )
        }
    }

    private fun currentCachePolicy(): NetStream.Cache =
        if (config.allowOfflineCache) NetStream.Cache.KEEP else NetStream.Cache.NONE

    private fun isLikelyPreview(formatDurationMs: Long?, expectedDurationMs: Long?): Boolean {
        if (formatDurationMs == null || expectedDurationMs == null) return false
        if (expectedDurationMs < 45_000L) return false
        return formatDurationMs < (expectedDurationMs * 0.5).toLong()
    }

    /**
     * Resolves a video-only (preferred) or HLS music video stream for `NetVideo`,
     * capped at `maxHeight` pixels (when > 0).
     */
    fun resolveVideo(
        videoId: String,
        maxHeight: Int,
        fallbackTitle: String,
        fallbackDurationMs: Long,
        fallbackThumb: String?,
    ): NetVideo? {
        client.ensureVisitorData()

        val startedAt = System.currentTimeMillis()
        val orderedClients = buildClientOrder(config.streamClient)

        for (ytClient in orderedClients) {
            if (System.currentTimeMillis() - startedAt > MAX_VIDEO_RESOLVE_BUDGET_MS) break

            val response = try {
                client.player(videoId = videoId, client = ytClient)
            } catch (_: IOException) {
                continue
            }

            val status = response.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
            if (status != "OK") continue

            val details = response.optJSONObject("videoDetails")
            val title = details?.optString("title")?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val durationMs = details?.optString("lengthSeconds")
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
                ?.times(1000L)
                ?: fallbackDurationMs

            val streamingData = response.optJSONObject("streamingData") ?: continue
            val apiExpireSec = streamingData.optString("expiresInSeconds").toLongOrNull()
                ?: streamingData.optLong("expiresInSeconds", -1L).takeIf { it > 0 }

            val candidates = extractVideoCandidates(streamingData, maxHeight)
            for (candidate in candidates.take(MAX_FORMATS_TO_PROBE)) {
                if (System.currentTimeMillis() - startedAt > MAX_VIDEO_RESOLVE_BUDGET_MS) break

                val plainStatus = client.probePlainRange(candidate.url, candidate.contentLength)
                val acceptedHeaders: Map<String, String>? = when {
                    plainStatus in 200..299 -> emptyMap()
                    else -> {
                        val uaHeaders = mapOf("User-Agent" to ytClient.userAgent)
                        if (client.probeRange(candidate.url, candidate.contentLength, uaHeaders) in 200..299) {
                            uaHeaders
                        } else {
                            null
                        }
                    }
                }
                if (acceptedHeaders != null) {
                    val expiresInSec = resolveExpireSeconds(apiExpireSec, candidate.url)
                    val stream = NetStream(
                        uri = candidate.url,
                        mimeType = candidate.mimeType,
                        bitrate = candidate.bitrate,
                        contentLength = candidate.contentLength,
                        expiresInSec = expiresInSec,
                        headers = acceptedHeaders,
                        format = NetStream.Format.FILE,
                        cache = currentCachePolicy(),
                    )
                    return NetVideo(
                        stream = stream,
                        title = title,
                        durationMs = durationMs,
                        thumbnail = fallbackThumb,
                        height = candidate.height,
                    )
                }
            }

            // Fallback to HLS manifest if direct video-only adaptiveFormats are unavailable
            val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.startsWith("https://") }
            if (hlsUrl != null && System.currentTimeMillis() - startedAt <= MAX_VIDEO_RESOLVE_BUDGET_MS) {
                val hlsHeaders: Map<String, String>? = when {
                    client.probeHlsManifest(hlsUrl) -> emptyMap()
                    else -> {
                        val uaHeaders = mapOf("User-Agent" to ytClient.userAgent)
                        if (client.probeHlsManifest(hlsUrl, uaHeaders)) uaHeaders else null
                    }
                }
                if (hlsHeaders != null) {
                    val expiresInSec = resolveExpireSeconds(apiExpireSec, hlsUrl)
                    val stream = NetStream(
                        uri = hlsUrl,
                        mimeType = "application/vnd.apple.mpegurl",
                        bitrate = 0,
                        contentLength = -1L,
                        expiresInSec = expiresInSec,
                        headers = hlsHeaders,
                        format = NetStream.Format.HLS,
                        cache = currentCachePolicy(),
                    )
                    return NetVideo(
                        stream = stream,
                        title = title,
                        durationMs = durationMs,
                        thumbnail = fallbackThumb,
                        height = maxHeight.coerceAtLeast(0),
                    )
                }
            }
        }
        return null
    }

    internal fun extractVideoCandidates(
        streamingData: JSONObject,
        maxHeight: Int,
    ): List<VideoFormatCandidate> {
        val adaptive = streamingData.optJSONArray("adaptiveFormats") ?: return emptyList()
        val formats = mutableListOf<VideoFormatCandidate>()
        for (i in 0 until adaptive.length()) {
            val obj = adaptive.optJSONObject(i) ?: continue
            val rawUrl = obj.optString("url").takeIf { it.startsWith("https://") } ?: continue
            val fullMime = obj.optString("mimeType")
            if (!fullMime.startsWith("video/", ignoreCase = true)) continue
            val height = obj.optInt("height", 0)
            if (height <= 0) continue

            val baseMime = fullMime.substringBefore(';').trim().lowercase()
            val bitrate = obj.optInt("averageBitrate").takeIf { it > 0 } ?: obj.optInt("bitrate", 0)
            val contentLength = obj.optString("contentLength").toLongOrNull()
                ?: obj.optLong("contentLength", -1L)
            val approxDurationMs = obj.optString("approxDurationMs").toLongOrNull()
                ?: obj.optLong("approxDurationMs", -1L).takeIf { it > 0 }
            val itag = obj.optInt("itag", 0)

            formats += VideoFormatCandidate(
                itag = itag,
                url = rawUrl,
                mimeType = baseMime,
                fullMimeType = fullMime,
                height = height,
                bitrate = bitrate,
                contentLength = contentLength,
                approxDurationMs = approxDurationMs,
            )
        }
        if (formats.isEmpty()) return emptyList()

        val cap = if (maxHeight > 0) maxHeight else 720
        val withinCap = formats.filter { it.height <= cap }
        val pool = withinCap.ifEmpty { formats }

        // Prefer H.264/MP4 (universal Android HW decode), highest height within cap, then bitrate
        return pool.sortedWith(
            compareByDescending<VideoFormatCandidate> { it.height <= cap }
                .thenByDescending { if (withinCap.isNotEmpty()) it.height else -it.height }
                .thenByDescending { it.mimeType == "video/mp4" && it.fullMimeType.contains("avc1", ignoreCase = true) }
                .thenByDescending { it.mimeType == "video/mp4" }
                .thenByDescending { it.bitrate },
        )
    }

    private fun getCached(key: String): NetStream? {
        val entry = streamCache[key] ?: return null
        val remainingSec = (entry.expiresAtMs - System.currentTimeMillis()) / 1000L
        if (remainingSec <= EXPIRY_SAFETY_SEC) {
            streamCache.remove(key)
            return null
        }
        return entry.stream.copy(expiresInSec = remainingSec)
    }

    private fun putCached(key: String, stream: NetStream, expiresInSec: Long) {
        if (streamCache.size >= MAX_CACHE_ENTRIES) {
            val now = System.currentTimeMillis()
            streamCache.entries.removeIf { it.value.expiresAtMs <= now + EXPIRY_SAFETY_SEC * 1000L }
            if (streamCache.size >= MAX_CACHE_ENTRIES) {
                streamCache.clear()
            }
        }
        streamCache[key] = CachedStream(
            stream = stream,
            expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L,
        )
    }

    private fun markClientFailed(videoId: String, clientKey: String) {
        failedClientsUntil["$videoId:$clientKey"] = System.currentTimeMillis() + FAILED_CLIENT_BACKOFF_MS
    }

    private fun isTemporarilyBlocked(videoId: String, clientKey: String): Boolean {
        val key = "$videoId:$clientKey"
        val until = failedClientsUntil[key] ?: return false
        if (until <= System.currentTimeMillis()) {
            failedClientsUntil.remove(key)
            return false
        }
        return true
    }

    companion object {
        private const val MAX_RESOLVE_BUDGET_MS = 11_500L
        private const val MAX_VIDEO_RESOLVE_BUDGET_MS = 22_000L
        private const val MAX_FORMATS_TO_PROBE = 3
        private const val MAX_CACHE_ENTRIES = 128
        private const val EXPIRY_SAFETY_SEC = 60L
        private const val DEFAULT_EXPIRE_SEC = 300L
        private const val FAILED_CLIENT_BACKOFF_MS = 10 * 60 * 1000L

        internal fun extractLoudnessLufs(playerResponse: JSONObject): Float? {
            val audioConfig = playerResponse.optJSONObject("playerConfig")
                ?.optJSONObject("audioConfig") ?: return null
            if (!audioConfig.has("loudnessDb")) return null
            val loudnessDb = audioConfig.optDouble("loudnessDb", Double.NaN)
            if (loudnessDb.isNaN()) return null
            val lufs = (-14.0 + loudnessDb).toFloat()
            return lufs.takeIf { it in -70f..0f }
        }

        internal fun extractPlayabilityReason(playability: JSONObject?, status: String): String {
            val direct = playability?.optString("reason").orEmpty().trim()
            if (direct.isNotEmpty()) return direct
            val errRenderer = playability?.optJSONObject("errorScreen")
                ?.optJSONObject("playerErrorMessageRenderer")
            val subreason = errRenderer?.optJSONObject("subreason")?.let { obj ->
                obj.optString("simpleText").takeIf { it.isNotBlank() }
                    ?: obj.optJSONArray("runs")?.let { runs ->
                        buildString {
                            for (i in 0 until runs.length()) {
                                append(runs.optJSONObject(i)?.optString("text").orEmpty())
                            }
                        }.trim().takeIf { it.isNotEmpty() }
                    }
            }
            if (!subreason.isNullOrBlank()) return subreason
            return status.ifBlank { "unplayable" }
        }

        internal fun classifyPlayabilityFailure(status: String, reason: String): NetUnavailable.Reason? {
            val s = status.uppercase()
            val r = reason.lowercase()
            return when {
                r.contains("not available in your country") ||
                    r.contains("not made this video available in your country") ||
                    r.contains("blocked it in your country") ||
                    r.contains("blocked in your country") ||
                    r.contains("not available in your region") ||
                    r.contains("geo") -> NetUnavailable.Reason.REGION

                r.contains("music premium") ||
                    r.contains("members-only") ||
                    r.contains("members only") ||
                    r.contains("join this channel") ||
                    r.contains("requires payment") ||
                    r.contains("subscription") -> NetUnavailable.Reason.PLAN

                r.contains("private video") ||
                    r.contains("video is private") ||
                    r.contains("has been removed") ||
                    r.contains("video removed") ||
                    r.contains("video is unavailable") ||
                    r.contains("no longer available") ||
                    r.contains("copyright claim") ||
                    r.contains("terminated") -> NetUnavailable.Reason.REMOVED

                r.contains("too many requests") ||
                    r.contains("rate limit") ||
                    r.contains("try again later") -> NetUnavailable.Reason.BUSY

                s == "LOGIN_REQUIRED" ||
                    s == "AGE_CHECK_REQUIRED" ||
                    s == "CONTENT_CHECK_REQUIRED" ||
                    r.contains("sign in") ||
                    r.contains("age-restricted") ||
                    r.contains("confirm your age") -> NetUnavailable.Reason.SIGN_IN

                s == "ERROR" -> NetUnavailable.Reason.REMOVED
                else -> null
            }
        }

        internal fun selectBestUnavailable(
            candidates: List<Pair<NetUnavailable.Reason, String>>,
        ): Pair<NetUnavailable.Reason, String>? {
            if (candidates.isEmpty()) return null
            val priority = mapOf(
                NetUnavailable.Reason.REGION to 0,
                NetUnavailable.Reason.REMOVED to 1,
                NetUnavailable.Reason.PLAN to 2,
                NetUnavailable.Reason.SIGN_IN to 3,
                NetUnavailable.Reason.BUSY to 4,
                NetUnavailable.Reason.OTHER to 5,
            )
            return candidates.minByOrNull { priority[it.first] ?: 99 }
        }

        internal fun resolveExpireSeconds(apiExpireSec: Long?, url: String): Long {
            if (apiExpireSec != null && apiExpireSec > 0) return apiExpireSec
            val expireEpoch = url.toHttpUrlOrNull()?.queryParameter("expire")?.toLongOrNull()
            if (expireEpoch != null) {
                val remaining = expireEpoch - (System.currentTimeMillis() / 1000L)
                if (remaining > 0) return remaining
            }
            return DEFAULT_EXPIRE_SEC
        }
    }
}
