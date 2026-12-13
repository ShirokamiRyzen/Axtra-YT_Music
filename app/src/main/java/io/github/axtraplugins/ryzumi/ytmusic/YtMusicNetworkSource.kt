package io.github.axtraplugins.ryzumi.ytmusic

import frb.axtra.network.NetArtist
import frb.axtra.network.NetKind
import frb.axtra.network.NetLink
import frb.axtra.network.NetList
import frb.axtra.network.NetLyrics
import frb.axtra.network.NetResult
import frb.axtra.network.NetStream
import frb.axtra.network.NetTrack
import frb.axtra.network.NetUris
import frb.axtra.network.NetVideo
import frb.axtra.network.NetworkSource
import io.github.axtraplugins.ryzumi.ytmusic.config.YtMusicConfig
import io.github.axtraplugins.ryzumi.ytmusic.innertube.InnerTubeClient
import io.github.axtraplugins.ryzumi.ytmusic.innertube.SearchParams
import io.github.axtraplugins.ryzumi.ytmusic.innertube.YouTubeClient
import io.github.axtraplugins.ryzumi.ytmusic.parser.YtMusicLinkParser
import io.github.axtraplugins.ryzumi.ytmusic.parser.YtMusicParsers
import io.github.axtraplugins.ryzumi.ytmusic.stream.YtMusicStreamResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class YtMusicNetworkSource(
    private val config: YtMusicConfig,
    private val client: InnerTubeClient = InnerTubeClient(config),
    private val streamResolver: YtMusicStreamResolver = YtMusicStreamResolver(client, config),
) : NetworkSource {

    private data class CachedOmv(val ref: YtMusicParsers.OfficialVideoRef?)
    private val omvCache = ConcurrentHashMap<String, CachedOmv>()

    override suspend fun search(query: String, kind: NetKind): List<NetResult> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()

        val params = when (kind) {
            NetKind.SONGS -> SearchParams.SONGS
            NetKind.ARTISTS -> SearchParams.ARTISTS
            NetKind.ALBUMS -> SearchParams.ALBUMS
            NetKind.PLAYLISTS -> SearchParams.COMMUNITY_PLAYLISTS
        }

        val response = client.search(trimmed, params)
        val results = YtMusicParsers.parseSearch(response, kind)

        if (kind == NetKind.PLAYLISTS && results.isEmpty()) {
            val featured = client.search(trimmed, SearchParams.FEATURED_PLAYLISTS)
            return@withContext YtMusicParsers.parseSearch(featured, kind)
        }
        results
    }

    override suspend fun playlist(id: String): NetList = withContext(Dispatchers.IO) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) throw IOException("Empty playlist id")

        val browseId = if (cleanId.startsWith("VL") || cleanId.startsWith("MPREb_")) cleanId else "VL$cleanId"
        val startedAt = System.currentTimeMillis()
        val firstResponse = client.browse(browseId = browseId)
        val firstPage = YtMusicParsers.parsePlaylistPage(firstResponse, cleanId)

        val tracks = firstPage.tracks.toMutableList()
        var continuation = firstPage.continuation
        var pagesFetched = 1

        while (
            continuation != null &&
            pagesFetched < MAX_PLAYLIST_PAGES &&
            tracks.size < MAX_PLAYLIST_TRACKS &&
            System.currentTimeMillis() - startedAt < PLAYLIST_BUDGET_MS
        ) {
            val contResponse = runCatching { client.browse(continuation = continuation) }.getOrNull() ?: break
            val contPage = YtMusicParsers.parsePlaylistContinuation(contResponse)
            if (contPage.tracks.isEmpty()) break
            tracks.addAll(contPage.tracks)
            continuation = contPage.continuation
            pagesFetched++
        }

        NetList(
            id = cleanId.removePrefix("VL"),
            title = firstPage.title,
            author = firstPage.author,
            tracks = tracks,
            kind = NetList.Kind.PLAYLIST,
        )
    }

    override suspend fun album(id: String): NetList = withContext(Dispatchers.IO) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) throw IOException("Empty album id")

        val browseId = if (cleanId.startsWith("OLAK5uy_")) "VL$cleanId" else cleanId
        val response = client.browse(browseId = browseId)
        YtMusicParsers.parseAlbumPage(response, cleanId)
    }

    override suspend fun artist(id: String): NetArtist = withContext(Dispatchers.IO) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) throw IOException("Empty artist id")

        val response = client.browse(browseId = cleanId)
        YtMusicParsers.parseArtistPage(response, cleanId)
    }

    override suspend fun song(uri: String): NetTrack = withContext(Dispatchers.IO) {
        val videoId = requireVideoId(uri)
        val clients = listOf(YouTubeClient.WEB_REMIX, YouTubeClient.ANDROID_VR_1_65_10)
        var baseTrack: NetTrack? = null
        var lastError: Exception? = null
        for (ytClient in clients) {
            try {
                val response = client.player(videoId = videoId, client = ytClient)
                baseTrack = YtMusicParsers.parsePlayerTrack(response, videoId)
                if (baseTrack != null) break
            } catch (e: IOException) {
                lastError = e
            }
        }
        val track = baseTrack ?: throw IOException("Could not load song details for $videoId", lastError)

        // Enrich with album, albumId, artistId, year, and explicit from `next` panel when available
        val panelTrack = runCatching {
            val nextResponse = client.next(videoId = videoId)
            YtMusicParsers.parseNextCurrentTrack(nextResponse, videoId)
        }.getOrNull()

        if (panelTrack != null) {
            track.copy(
                artist = panelTrack.artist ?: track.artist,
                artistId = panelTrack.artistId ?: track.artistId,
                album = panelTrack.album ?: track.album,
                albumId = panelTrack.albumId ?: track.albumId,
                year = if (panelTrack.year in 1000..9999) panelTrack.year else track.year,
                explicit = panelTrack.explicit || track.explicit,
                thumbnail = panelTrack.thumbnail ?: track.thumbnail,
                durationMs = if (track.durationMs > 0L) track.durationMs else panelTrack.durationMs,
            )
        } else {
            track
        }
    }

    override suspend fun similar(uri: String): List<NetTrack> = withContext(Dispatchers.IO) {
        val videoId = requireVideoId(uri)
        val response = client.next(videoId = videoId, playlistId = "RDAMVM$videoId")
        YtMusicParsers.parseNextSimilar(response, seedVideoId = videoId)
    }

    override suspend fun stream(uri: String): NetStream = withContext(Dispatchers.IO) {
        val videoId = requireVideoId(uri)
        streamResolver.resolve(videoId)
    }

    override suspend fun link(text: String): NetLink? = YtMusicLinkParser.parse(text)

    override suspend fun lyrics(uri: String): NetLyrics? = withContext(Dispatchers.IO) {
        val videoId = requireVideoId(uri)
        // 1. Try ANDROID_MUSIC first because it returns timed / synced LRC lyrics when available
        val mobileLyrics = runCatching {
            val nextResp = client.next(videoId = videoId, client = YouTubeClient.ANDROID_MUSIC)
            val browseId = YtMusicParsers.parseLyricsBrowseId(nextResp) ?: return@runCatching null
            val browseResp = client.browse(browseId = browseId, client = YouTubeClient.ANDROID_MUSIC)
            YtMusicParsers.parseLyrics(browseResp)
        }.getOrNull()
        if (mobileLyrics != null) return@withContext mobileLyrics

        // 2. Fallback to WEB_REMIX lyrics (plain text)
        val nextResponse = runCatching { client.next(videoId = videoId) }.getOrNull() ?: return@withContext null
        val lyricsBrowseId = YtMusicParsers.parseLyricsBrowseId(nextResponse) ?: return@withContext null
        val lyricsResponse = runCatching { client.browse(browseId = lyricsBrowseId) }.getOrNull() ?: return@withContext null
        YtMusicParsers.parseLyrics(lyricsResponse)
    }

    override suspend fun video(uri: String, maxHeight: Int): NetVideo? = withContext(Dispatchers.IO) {
        val videoId = requireVideoId(uri)
        val cached = omvCache[videoId]
        val omv = if (cached != null) {
            cached.ref
        } else {
            val resolved = resolveOfficialVideoRef(videoId)
            if (omvCache.size >= MAX_OMV_CACHE_ENTRIES) omvCache.clear()
            omvCache[videoId] = CachedOmv(resolved)
            resolved
        } ?: return@withContext null

        streamResolver.resolveVideo(
            videoId = omv.videoId,
            maxHeight = maxHeight,
            fallbackTitle = omv.title,
            fallbackDurationMs = omv.durationMs,
            fallbackThumb = omv.thumbnail,
        )
    }

    private fun resolveOfficialVideoRef(videoId: String): YtMusicParsers.OfficialVideoRef? {
        val nextResponse = runCatching { client.next(videoId = videoId) }.getOrNull()
        if (nextResponse != null) {
            YtMusicParsers.parseOfficialMusicVideo(nextResponse, seedVideoId = videoId)?.let { return it }
        }
        // Strict fallback: search YT Music Videos for the artist's own Official Music Video (OMV)
        val track = nextResponse?.let { YtMusicParsers.parseNextCurrentTrack(it, videoId) }
            ?: runCatching {
                val playerResp = client.player(videoId = videoId, client = YouTubeClient.WEB_REMIX)
                YtMusicParsers.parsePlayerTrack(playerResp, videoId)
            }.getOrNull()
            ?: return null
        val artist = track.artist?.takeIf { it.isNotBlank() } ?: return null
        val query = "${track.title} $artist"
        val searchResp = runCatching { client.search(query, SearchParams.VIDEOS) }.getOrNull() ?: return null
        return YtMusicParsers.parseOfficialMusicVideoFromSearch(
            root = searchResp,
            expectedArtist = artist,
            expectedArtistId = track.artistId,
        )
    }

    override suspend fun exportSettings(): String? = config.exportNonAuthSettingsJson()

    override suspend fun importSettings(settings: String) {
        config.importNonAuthSettingsJson(settings)
        clearCaches()
    }

    override suspend fun feed(): List<NetTrack> = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val seen = HashSet<String>()
        val out = mutableListOf<NetTrack>()

        fun addUnique(tracks: List<NetTrack>) {
            for (t in tracks) {
                if (out.size >= MAX_FEED_TRACKS) break
                if (seen.add(t.uri)) out += t
            }
        }

        // 1. YouTube Music Home (Quick Picks, Listen Again, Mixes)
        val firstHome = client.browse(browseId = "FEmusic_home")
        val firstPage = YtMusicParsers.parseHomeFeedPage(firstHome, maxTracks = MAX_FEED_TRACKS)
        addUnique(firstPage.tracks)

        // 2. One Home continuation page for deeper recommendations if within budget
        val nextToken = firstPage.continuation
        if (nextToken != null && out.size < MAX_FEED_TRACKS && System.currentTimeMillis() - startedAt < FEED_BUDGET_MS) {
            runCatching {
                val contResp = client.browse(continuation = nextToken)
                YtMusicParsers.parseHomeFeedPage(contResp, maxTracks = MAX_FEED_TRACKS - out.size).tracks
            }.getOrNull()?.let(::addUnique)
        }

        // 3. When logged in with cookies, also include recent Liked Music (VLLM) tracks
        if (!config.cookie.isNullOrBlank() && out.size < MAX_FEED_TRACKS && System.currentTimeMillis() - startedAt < FEED_BUDGET_MS) {
            runCatching {
                val likedResp = client.browse(browseId = "VLLM")
                YtMusicParsers.parsePlaylistPage(likedResp, "LM").tracks
            }.getOrNull()?.let(::addUnique)
        }

        out
    }

    fun clearCaches() {
        omvCache.clear()
        streamResolver.clearCache()
        client.clearSession()
    }

    private fun requireVideoId(uri: String): String {
        val scheme = NetUris.schemeOf(uri)
        if (scheme != YtMusicParsers.SCHEME) {
            throw IOException("Unsupported URI scheme: $uri")
        }
        return NetUris.idOf(uri)?.takeIf { it.isNotBlank() }
            ?: throw IOException("Missing video id in URI: $uri")
    }

    companion object {
        private const val MAX_PLAYLIST_PAGES = 20
        private const val MAX_PLAYLIST_TRACKS = 2000
        private const val PLAYLIST_BUDGET_MS = 24_000L
        private const val MAX_FEED_TRACKS = 120
        private const val FEED_BUDGET_MS = 18_000L
        private const val MAX_OMV_CACHE_ENTRIES = 256
    }
}
