package io.github.axtraplugins.ryzumi.ytmusic.parser

import frb.axtra.network.NetLink
import frb.axtra.network.NetUris
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object YtMusicLinkParser {
    const val SCHEME = "ytmusic"

    private val URL_REGEX = Regex(
        """(?:https?://)?(?:(?:music|www|m)\.)?(?:youtube\.com|youtu\.be)/[^\s<>"]+""",
        RegexOption.IGNORE_CASE,
    )
    private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val YOUTUBE_HOSTS = setOf(
        "music.youtube.com",
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "youtu.be",
    )

    fun parse(text: String, allowNonMusic: Boolean = true): NetLink? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        // Direct plugin URI: ytmusic:<videoId>
        if (NetUris.schemeOf(trimmed).equals(SCHEME, ignoreCase = true)) {
            val videoId = NetUris.idOf(trimmed)?.trim()
            if (videoId != null && VIDEO_ID_REGEX.matches(videoId)) {
                return NetLink.Song(NetUris.of(SCHEME, videoId), null)
            }
            return null
        }

        val rawMatch = URL_REGEX.find(trimmed)?.value ?: return null
        val withScheme = if (rawMatch.startsWith("http://", ignoreCase = true) || rawMatch.startsWith("https://", ignoreCase = true)) {
            rawMatch
        } else {
            "https://$rawMatch"
        }
        val url = withScheme.trimEnd('.', ',', ')', ']', '!', '?').toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        if (host !in YOUTUBE_HOSTS) return null
        if (!allowNonMusic && host != "music.youtube.com") return null

        val segments = url.pathSegments.filter { it.isNotBlank() }

        // Short links: https://youtu.be/<videoId>?list=...
        if (host == "youtu.be") {
            val videoId = segments.firstOrNull()?.takeIf { VIDEO_ID_REGEX.matches(it) } ?: return null
            val listId = url.queryParameter("list")?.takeIf { it.isNotBlank() }
            return NetLink.Song(NetUris.of(SCHEME, videoId), listId)
        }

        val first = segments.firstOrNull()?.lowercase()
        return when (first) {
            "watch" -> {
                val videoId = url.queryParameter("v")?.takeIf { VIDEO_ID_REGEX.matches(it) } ?: return null
                val listId = url.queryParameter("list")?.takeIf { it.isNotBlank() }
                NetLink.Song(NetUris.of(SCHEME, videoId), listId)
            }

            "shorts", "live", "embed", "v" -> {
                if (!allowNonMusic) return null
                val videoId = segments.getOrNull(1)?.takeIf { VIDEO_ID_REGEX.matches(it) } ?: return null
                NetLink.Song(NetUris.of(SCHEME, videoId), null)
            }

            "playlist" -> {
                val listId = url.queryParameter("list")?.takeIf { it.isNotBlank() } ?: return null
                if (listId.startsWith("OLAK5uy_")) {
                    NetLink.Album(listId)
                } else {
                    NetLink.Playlist(listId)
                }
            }

            "channel" -> {
                val channelId = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
                NetLink.Artist(channelId)
            }

            "browse" -> {
                val browseId = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
                when {
                    browseId.startsWith("MPREb_") -> NetLink.Album(browseId)
                    browseId.startsWith("OLAK5uy_") -> NetLink.Album(browseId)
                    browseId.startsWith("VLOLAK5uy_") -> NetLink.Album(browseId.removePrefix("VL"))
                    browseId.startsWith("UC") -> NetLink.Artist(browseId)
                    browseId.startsWith("VL") -> NetLink.Playlist(browseId.removePrefix("VL"))
                    else -> NetLink.Playlist(browseId)
                }
            }

            else -> null
        }
    }
}
