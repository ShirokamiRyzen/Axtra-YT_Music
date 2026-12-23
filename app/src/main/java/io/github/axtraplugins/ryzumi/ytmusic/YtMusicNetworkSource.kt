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
import kotlin.math.abs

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

        // If the user pasted a YouTube / YouTube Music link directly into the plugin search bar,
        // resolve it immediately instead of sending the raw URL to YouTube's text search.
        YtMusicLinkParser.parse(trimmed, allowNonMusic = config.allowNonMusic)?.let { parsedLink ->
            resolveLinkAsSearchResults(parsedLink, kind)?.let { return@withContext it }
        }

        // Support explicit `video:` / `mv:` prefix in Songs tab to search YouTube Music Videos directly
        var effectiveQuery = trimmed
        if (kind == NetKind.SONGS) {
            val videoQuery = stripVideoPrefix(trimmed)
            if (videoQuery != null) {
                if (videoQuery.isEmpty()) return@withContext emptyList()
                if (config.allowNonMusic) {
                    val videoResp = client.search(videoQuery, SearchParams.VIDEOS)
                    return@withContext YtMusicParsers.parseSearch(videoResp, NetKind.SONGS)
                }
                effectiveQuery = videoQuery
            }
        }

        val params = when (kind) {
            NetKind.SONGS -> SearchParams.SONGS
            NetKind.ARTISTS -> SearchParams.ARTISTS
            NetKind.ALBUMS -> SearchParams.ALBUMS
            NetKind.PLAYLISTS -> SearchParams.COMMUNITY_PLAYLISTS
        }

        val response = client.search(effectiveQuery, params)
        val results = YtMusicParsers.parseSearch(response, kind)

        if (kind == NetKind.SONGS && config.allowNonMusic && config.includeVideosInSearch) {
            val videoHits = runCatching {
                val videoResp = client.search(effectiveQuery, SearchParams.VIDEOS)
                YtMusicParsers.parseSearch(videoResp, NetKind.SONGS)
            }.getOrDefault(emptyList())
            if (videoHits.isNotEmpty()) {
                return@withContext mergeSongsAndVideos(results, videoHits)
            }
        }

        if (kind == NetKind.PLAYLISTS && results.isEmpty()) {
            val featured = client.search(effectiveQuery, SearchParams.FEATURED_PLAYLISTS)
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
        val startedAt = System.currentTimeMillis()
        val seenUris = HashSet<String>().apply { add(NetUris.of(YtMusicParsers.SCHEME, videoId)) }
        val usedSeeds = HashSet<String>().apply { add(videoId) }
        val seenTokens = HashSet<String>()
        val radioTracks = mutableListOf<NetTrack>()
        var uniqueRadioCount = 0
        var contPages = 0

        fun appendTracks(tracks: List<NetTrack>): Int {
            var added = 0
            for (t in tracks) {
                radioTracks.add(t)
                if (seenUris.add(t.uri)) {
                    uniqueRadioCount++
                    added++
                }
            }
            return added
        }

        fun drainContinuations(initialToken: String?, currentSeedId: String): Int {
            var token = initialToken
            var totalAdded = 0
            while (
                uniqueRadioCount < TARGET_RADIO_TRACKS &&
                token != null &&
                contPages < MAX_RADIO_CONTINUATION_PAGES &&
                System.currentTimeMillis() - startedAt < SIMILAR_BUDGET_MS
            ) {
                if (!seenTokens.add(token)) break
                val contResp = runCatching { client.next(continuation = token) }.getOrNull() ?: break
                val contPage = YtMusicParsers.parseNextRadioContinuation(contResp, seedVideoId = currentSeedId)
                val added = appendTracks(contPage.tracks)
                contPages++
                totalAdded += added
                token = contPage.continuation
                if (added == 0) break
            }
            return totalAdded
        }

        val response = client.next(videoId = videoId, playlistId = "RDAMVM$videoId")
        val primary = YtMusicParsers.parseNextRadioPage(response, seedVideoId = videoId)
        appendTracks(primary.tracks)

        var continuation = primary.continuation
        var relatedBrowseId = primary.relatedBrowseId
        var seedTrack = primary.seedTrack
        var automix = primary.automix

        // 1. Automix fallback if RDAMVM returned very few tracks
        if (uniqueRadioCount < MIN_PRIMARY_RADIO_TRACKS && System.currentTimeMillis() - startedAt < SIMILAR_BUDGET_MS) {
            if (automix == null) {
                val fallbackResp = runCatching { client.next(videoId = videoId) }.getOrNull()
                if (fallbackResp != null) {
                    val fallbackPage = YtMusicParsers.parseNextRadioPage(fallbackResp, seedVideoId = videoId)
                    automix = fallbackPage.automix
                    if (relatedBrowseId == null) relatedBrowseId = fallbackPage.relatedBrowseId
                    if (seedTrack == null) seedTrack = fallbackPage.seedTrack
                }
            }
            val automixRef = automix
            if (automixRef != null && System.currentTimeMillis() - startedAt < SIMILAR_BUDGET_MS) {
                val automixResp = runCatching {
                    client.next(
                        videoId = videoId,
                        playlistId = automixRef.playlistId,
                        params = automixRef.params,
                    )
                }.getOrNull()
                if (automixResp != null) {
                    val automixPage = YtMusicParsers.parseNextRadioPage(automixResp, seedVideoId = videoId)
                    appendTracks(automixPage.tracks)
                    if (continuation == null) continuation = automixPage.continuation
                    if (relatedBrowseId == null) relatedBrowseId = automixPage.relatedBrowseId
                    if (seedTrack == null) seedTrack = automixPage.seedTrack
                }
            }
        }

        // 2. Drain multi-page radio continuations
        drainContinuations(continuation, videoId)

        // 3. Tail-reseed from the last unused track to build a deep overnight queue
        var reseedCount = 0
        while (
            uniqueRadioCount < TARGET_RADIO_TRACKS &&
            reseedCount < MAX_RADIO_RESEEDS &&
            System.currentTimeMillis() - startedAt < SIMILAR_BUDGET_MS
        ) {
            var nextSeedId: String? = null
            for (i in radioTracks.indices.reversed()) {
                val candidateId = NetUris.idOf(radioTracks[i].uri)?.takeIf { it.isNotBlank() } ?: continue
                if (candidateId !in usedSeeds) {
                    nextSeedId = candidateId
                    break
                }
            }
            if (nextSeedId == null) break
            usedSeeds.add(nextSeedId)
            reseedCount++

            val reseedResp = runCatching {
                client.next(videoId = nextSeedId, playlistId = "RDAMVM$nextSeedId")
            }.getOrNull() ?: break
            val reseedPage = YtMusicParsers.parseNextRadioPage(reseedResp, seedVideoId = nextSeedId)
            val addedFromSeed = appendTracks(reseedPage.tracks)
            val addedFromCont = drainContinuations(reseedPage.continuation, nextSeedId)
            if (addedFromSeed + addedFromCont == 0) break
        }

        // 4. Enrich with "You might also like" from the Related tab (MPTRt_...) when needed
        val relatedTracks = if (
            (!config.pureYtMusicRadio || uniqueRadioCount < MIN_PRIMARY_RADIO_TRACKS) &&
            relatedBrowseId != null &&
            System.currentTimeMillis() - startedAt < SIMILAR_BUDGET_MS
        ) {
            runCatching {
                val relResp = client.browse(browseId = relatedBrowseId)
                YtMusicParsers.parseRelatedSongs(relResp, seedVideoId = videoId)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        buildSimilarQueue(
            seedVideoId = videoId,
            seedTrack = seedTrack,
            radioTracks = radioTracks,
            relatedTracks = relatedTracks,
            maxTracks = MAX_SIMILAR_TRACKS,
            pureMode = config.pureYtMusicRadio,
        )
    }

    override suspend fun find(song: NetTrack): List<NetTrack> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<NetTrack>()

        // 1. If the other source provided an ISRC, search YT Music directly by ISRC first.
        val isrc = song.isrc?.trim()?.takeIf { it.isNotBlank() }
        if (isrc != null) {
            val isrcTracks = runCatching {
                val resp = client.search(isrc, SearchParams.SONGS)
                YtMusicParsers.parseSearch(resp, NetKind.SONGS)
                    .mapNotNull { (it as? NetResult.Song)?.track }
            }.getOrDefault(emptyList())

            if (isrcTracks.isNotEmpty()) {
                val ranked = rankFindCandidates(song, isrcTracks)
                if (ranked.isNotEmpty() && scoreFindCandidate(song, ranked.first()) >= 40) {
                    return@withContext ranked.take(MAX_FIND_RESULTS)
                }
                candidates.addAll(isrcTracks)
            }
        }

        // 2. Fallback / complement with title + artist search in Songs tab.
        val query = buildString {
            append(song.title.trim())
            val artist = song.artist?.trim().orEmpty()
            if (artist.isNotEmpty()) {
                if (isNotEmpty()) append(' ')
                append(artist)
            }
        }.trim()
        if (query.isNotEmpty()) {
            val textTracks = runCatching {
                val resp = client.search(query, SearchParams.SONGS)
                YtMusicParsers.parseSearch(resp, NetKind.SONGS)
                    .mapNotNull { (it as? NetResult.Song)?.track }
            }.getOrDefault(emptyList())
            candidates.addAll(textTracks)
        }

        rankFindCandidates(song, candidates).take(MAX_FIND_RESULTS)
    }

    override suspend fun stream(uri: String): NetStream = withContext(Dispatchers.IO) {
        val videoId = requireVideoId(uri)
        streamResolver.resolve(videoId)
    }

    override suspend fun link(text: String): NetLink? =
        YtMusicLinkParser.parse(text, allowNonMusic = config.allowNonMusic)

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
            expectedTitle = track.title,
            expectedArtist = artist,
            expectedArtistId = track.artistId,
        )
    }

    private suspend fun resolveLinkAsSearchResults(link: NetLink, kind: NetKind): List<NetResult>? =
        runCatching {
            when (link) {
                is NetLink.Song -> {
                    val track = song(link.uri)
                    listOf(NetResult.Song(track))
                }
                is NetLink.Album -> {
                    val albumList = album(link.id)
                    when (kind) {
                        NetKind.SONGS -> albumList.tracks.map { NetResult.Song(it) }
                        else -> listOf(
                            NetResult.Album(
                                id = albumList.id,
                                title = albumList.title,
                                caption = albumList.author,
                                thumbnail = albumList.tracks.firstOrNull()?.thumbnail,
                            ),
                        )
                    }
                }
                is NetLink.Playlist -> {
                    val pl = playlist(link.id)
                    when (kind) {
                        NetKind.SONGS -> pl.tracks.map { NetResult.Song(it) }
                        else -> listOf(
                            NetResult.Playlist(
                                id = pl.id,
                                title = pl.title,
                                caption = pl.author ?: "${pl.tracks.size} songs",
                                thumbnail = pl.tracks.firstOrNull()?.thumbnail,
                            ),
                        )
                    }
                }
                is NetLink.Artist -> {
                    val art = artist(link.id)
                    when (kind) {
                        NetKind.SONGS -> art.songs.map { NetResult.Song(it) }
                        else -> listOf(
                            NetResult.Artist(
                                id = art.id,
                                name = art.name,
                                caption = null,
                                thumbnail = art.thumbnail,
                            ),
                        )
                    }
                }
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }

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

    suspend fun accountInfo(): YtMusicParsers.AccountInfo? = withContext(Dispatchers.IO) {
        if (config.cookie.isNullOrBlank()) return@withContext null
        val response = client.accountMenu()
        YtMusicParsers.parseAccountMenu(response)
    }

    suspend fun userPlaylists(): List<YtMusicParsers.LibraryItemRef> = withContext(Dispatchers.IO) {
        if (config.cookie.isNullOrBlank()) return@withContext emptyList()
        val response = client.browse(browseId = "FEmusic_liked_playlists")
        YtMusicParsers.parseLibraryItems(response, isAlbum = false)
    }

    suspend fun userAlbums(): List<YtMusicParsers.LibraryItemRef> = withContext(Dispatchers.IO) {
        if (config.cookie.isNullOrBlank()) return@withContext emptyList()
        val response = client.browse(browseId = "FEmusic_liked_albums")
        YtMusicParsers.parseLibraryItems(response, isAlbum = true)
    }

    fun clearCaches() {
        omvCache.clear()
        streamResolver.clearCache()
        client.clearSession()
    }

    private fun stripVideoPrefix(query: String): String? {
        val lower = query.lowercase()
        return when {
            lower.startsWith("video:") -> query.substring(6).trim()
            lower.startsWith("mv:") -> query.substring(3).trim()
            else -> null
        }
    }

    private fun mergeSongsAndVideos(
        songs: List<NetResult>,
        videos: List<NetResult>,
    ): List<NetResult> {
        val seen = HashSet<String>()
        val out = mutableListOf<NetResult>()

        fun addIfNew(item: NetResult) {
            val key = (item as? NetResult.Song)?.track?.uri ?: return
            if (seen.add(key)) out += item
        }

        // Keep top songs first, then top relevant videos (e.g. Live Performances / MVs), then remaining songs
        val headSongs = songs.take(TOP_SONGS_BEFORE_VIDEOS)
        val tailSongs = songs.drop(TOP_SONGS_BEFORE_VIDEOS)
        headSongs.forEach(::addIfNew)
        videos.take(MAX_MERGED_VIDEOS).forEach(::addIfNew)
        tailSongs.forEach(::addIfNew)
        return out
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
        private const val TOP_SONGS_BEFORE_VIDEOS = 5
        private const val MAX_MERGED_VIDEOS = 8
        private const val MAX_FIND_RESULTS = 5
        private const val SIMILAR_BUDGET_MS = 20_000L
        private const val MIN_PRIMARY_RADIO_TRACKS = 5
        private const val TARGET_RADIO_TRACKS = 200
        private const val MAX_SIMILAR_TRACKS = 200
        private const val MAX_RADIO_CONTINUATION_PAGES = 10
        private const val MAX_RADIO_RESEEDS = 5
        private const val RADIO_HEAD_COUNT = 4
        private const val ARTIST_MIN_GAP = 2
        private const val MAX_SEED_ARTIST_IN_TOP_WINDOW = 3
        private const val TOP_WINDOW_SIZE = 15

        private val PAREN_REGEX = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
        private val SPACE_REGEX = Regex("\\s+")
        private val NOISE_TITLE_KEYWORDS = listOf(
            "karaoke",
            "made popular by",
            "in the style of",
            "originally performed by",
            "tribute to",
        )

        internal fun buildSimilarQueue(
            seedVideoId: String,
            seedTrack: NetTrack?,
            radioTracks: List<NetTrack>,
            relatedTracks: List<NetTrack>,
            maxTracks: Int = MAX_SIMILAR_TRACKS,
            pureMode: Boolean = true,
        ): List<NetTrack> {
            val seedUri = NetUris.of(YtMusicParsers.SCHEME, seedVideoId)
            val seedSignature = seedTrack?.let(::trackDedupeKey)
            val seedArtist = normalizePrimaryArtist(seedTrack?.artist)
            val seedIsNoise = seedTrack?.let(::isLowQualityQueueNoise) == true

            val seenUris = HashSet<String>().apply { add(seedUri) }
            val seenKeys = HashSet<String>().apply { if (seedSignature != null) add(seedSignature) }

            fun dedupe(tracks: List<NetTrack>): List<NetTrack> {
                val out = mutableListOf<NetTrack>()
                for (track in tracks) {
                    if (!seenUris.add(track.uri)) continue
                    val key = trackDedupeKey(track)
                    if (key != null && !seenKeys.add(key)) continue
                    out += track
                }
                return out
            }

            val dedupedRadio = dedupe(radioTracks)
            val dedupedRelated = dedupe(relatedTracks)

            if (pureMode) {
                return if (dedupedRadio.size >= MIN_PRIMARY_RADIO_TRACKS) {
                    dedupedRadio.take(maxTracks)
                } else {
                    (dedupedRadio + dedupedRelated).take(maxTracks)
                }
            }

            val combinedCount = dedupedRadio.size + dedupedRelated.size
            val cleanRadio = filterQueueNoise(dedupedRadio, seedIsNoise, combinedCount)
            val cleanRelated = filterQueueNoise(dedupedRelated, seedIsNoise, combinedCount)

            // Keep top radio tracks first, then interleave unique Related tracks every 3 radio tracks
            val blended = mutableListOf<NetTrack>()
            val head = cleanRadio.take(RADIO_HEAD_COUNT)
            val tailRadio = cleanRadio.drop(RADIO_HEAD_COUNT)
            blended.addAll(head)

            var relatedIdx = 0
            for (i in tailRadio.indices) {
                blended.add(tailRadio[i])
                if ((i + 1) % 3 == 0 && relatedIdx < cleanRelated.size) {
                    blended.add(cleanRelated[relatedIdx++])
                }
            }
            while (relatedIdx < cleanRelated.size) {
                blended.add(cleanRelated[relatedIdx++])
            }

            return smoothArtistSpacing(blended, seedArtist).take(maxTracks)
        }

        private fun filterQueueNoise(
            tracks: List<NetTrack>,
            seedIsNoise: Boolean,
            totalCandidateCount: Int,
        ): List<NetTrack> {
            if (seedIsNoise || tracks.isEmpty()) return tracks
            val filtered = tracks.filterNot(::isLowQualityQueueNoise)
            return if (filtered.isNotEmpty() || totalCandidateCount >= 10) filtered else tracks
        }

        private fun isLowQualityQueueNoise(track: NetTrack): Boolean {
            val titleLower = track.title.lowercase()
            val artistLower = track.artist.orEmpty().lowercase()
            return NOISE_TITLE_KEYWORDS.any { kw ->
                titleLower.contains(kw) || artistLower.contains(kw)
            }
        }

        private fun smoothArtistSpacing(
            tracks: List<NetTrack>,
            seedArtist: String?,
        ): List<NetTrack> {
            if (tracks.size <= 2) return tracks
            val remaining = tracks.toMutableList()
            val result = mutableListOf<NetTrack>()
            var seedArtistInTop = 0

            while (remaining.isNotEmpty()) {
                val recentArtists = result.takeLast(ARTIST_MIN_GAP)
                    .mapNotNull { normalizePrimaryArtist(it.artist) }
                val inTopWindow = result.size < TOP_WINDOW_SIZE

                val pickIdx = remaining.indexOfFirst { candidate ->
                    val artist = normalizePrimaryArtist(candidate.artist)
                    val tooClose = artist != null && artist in recentArtists
                    val exceedsSeedCap = inTopWindow &&
                        seedArtist != null &&
                        artist == seedArtist &&
                        seedArtistInTop >= MAX_SEED_ARTIST_IN_TOP_WINDOW
                    !tooClose && !exceedsSeedCap
                }.takeIf { it >= 0 } ?: 0

                val chosen = remaining.removeAt(pickIdx)
                if (inTopWindow && seedArtist != null && normalizePrimaryArtist(chosen.artist) == seedArtist) {
                    seedArtistInTop++
                }
                result.add(chosen)
            }
            return result
        }

        private fun trackDedupeKey(track: NetTrack): String? {
            val baseTitle = normalizeForMatch(track.title.replace(PAREN_REGEX, " "))
                .ifEmpty { normalizeForMatch(track.title) }
            val artist = normalizePrimaryArtist(track.artist) ?: return null
            if (baseTitle.isEmpty()) return null
            return "$baseTitle|$artist"
        }

        private fun normalizePrimaryArtist(raw: String?): String? {
            val primary = raw?.split(",", "&", " feat.", " ft.", " x ", "·")
                ?.firstOrNull()
                ?.let(::normalizeForMatch)
                ?.takeIf { it.isNotBlank() }
            return primary
        }

        internal fun rankFindCandidates(target: NetTrack, candidates: List<NetTrack>): List<NetTrack> {
            val unique = candidates.distinctBy { it.uri }
            if (unique.size <= 1) return unique
            return unique
                .mapIndexed { idx, track -> Triple(track, scoreFindCandidate(target, track), idx) }
                .sortedWith(compareByDescending<Triple<NetTrack, Int, Int>> { it.second }.thenBy { it.third })
                .map { it.first }
        }

        internal fun scoreFindCandidate(target: NetTrack, candidate: NetTrack): Int {
            var score = 0

            val targetTitle = normalizeForMatch(target.title)
            val candTitle = normalizeForMatch(candidate.title)
            val targetBase = normalizeForMatch(target.title.replace(PAREN_REGEX, " "))
            val candBase = normalizeForMatch(candidate.title.replace(PAREN_REGEX, " "))
            if (targetTitle.isNotEmpty() && candTitle.isNotEmpty()) {
                score += when {
                    targetTitle == candTitle -> 50
                    targetBase.isNotEmpty() && targetBase == candBase -> 40
                    candTitle.contains(targetTitle) || targetTitle.contains(candTitle) -> 30
                    tokenOverlap(targetBase.ifEmpty { targetTitle }, candBase.ifEmpty { candTitle }) >= 0.5 -> 15
                    else -> -15
                }
            }

            val targetArtist = normalizeForMatch(target.artist.orEmpty())
            val candArtist = normalizeForMatch(candidate.artist.orEmpty())
            if (targetArtist.isNotEmpty() && candArtist.isNotEmpty()) {
                score += when {
                    targetArtist == candArtist -> 35
                    candArtist.contains(targetArtist) || targetArtist.contains(candArtist) -> 30
                    tokenOverlap(targetArtist, candArtist) >= 0.5 -> 20
                    else -> -10
                }
            }

            if (target.durationMs > 0L && candidate.durationMs > 0L) {
                val diff = abs(target.durationMs - candidate.durationMs)
                score += when {
                    diff <= 3_000L -> 40
                    diff <= 8_000L -> 25
                    diff <= 15_000L -> 10
                    diff > 30_000L -> -25
                    else -> 0
                }
            }

            val targetAlbum = normalizeForMatch(target.album.orEmpty())
            val candAlbum = normalizeForMatch(candidate.album.orEmpty())
            if (targetAlbum.isNotEmpty() && candAlbum.isNotEmpty() &&
                (targetAlbum == candAlbum || candAlbum.contains(targetAlbum) || targetAlbum.contains(candAlbum))
            ) {
                score += 10
            }

            return score
        }

        private fun normalizeForMatch(value: String): String =
            value.lowercase()
                .replace(NON_ALNUM_REGEX, " ")
                .replace(SPACE_REGEX, " ")
                .trim()

        private fun tokenOverlap(a: String, b: String): Double {
            val ta = a.split(' ').filter { it.length > 1 }.toSet()
            val tb = b.split(' ').filter { it.length > 1 }.toSet()
            if (ta.isEmpty() || tb.isEmpty()) return 0.0
            val common = ta.intersect(tb).size
            return common.toDouble() / minOf(ta.size, tb.size).toDouble()
        }
    }
}
