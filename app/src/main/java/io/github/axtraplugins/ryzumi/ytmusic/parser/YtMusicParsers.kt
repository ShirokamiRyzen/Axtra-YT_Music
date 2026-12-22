package io.github.axtraplugins.ryzumi.ytmusic.parser

import frb.axtra.network.NetArtist
import frb.axtra.network.NetKind
import frb.axtra.network.NetList
import frb.axtra.network.NetLyrics
import frb.axtra.network.NetResult
import frb.axtra.network.NetTrack
import frb.axtra.network.NetUris
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure org.json parsers for YouTube Music InnerTube responses.
 * Produces Axtra Network contract models directly with zero reflection.
 */
object YtMusicParsers {
    const val SCHEME = YtMusicLinkParser.SCHEME

    data class PlaylistPageResult(
        val title: String,
        val author: String?,
        val tracks: List<NetTrack>,
        val continuation: String?,
    )

    data class ContinuationResult(
        val tracks: List<NetTrack>,
        val continuation: String?,
    )

    data class HomeFeedPageResult(
        val tracks: List<NetTrack>,
        val continuation: String?,
    )

    data class OfficialVideoRef(
        val videoId: String,
        val title: String,
        val durationMs: Long,
        val thumbnail: String?,
    )

    data class AutomixRef(
        val playlistId: String,
        val params: String?,
    )

    data class NextRadioPageResult(
        val tracks: List<NetTrack>,
        val continuation: String?,
        val automix: AutomixRef?,
        val relatedBrowseId: String?,
        val seedTrack: NetTrack?,
    )

    data class AccountInfo(
        val name: String,
        val handle: String?,
        val avatarUrl: String?,
    )

    data class LibraryItemRef(
        val id: String,
        val title: String,
        val subtitle: String?,
        val isAlbum: Boolean,
    )

    fun parseAccountMenu(root: JSONObject): AccountInfo? {
        val actions = root.optJSONArray("actions")
        var header: JSONObject? = null
        if (actions != null) {
            for (i in 0 until actions.length()) {
                val candidate = actions.optJSONObject(i)
                    ?.optJSONObject("openPopupAction")
                    ?.optJSONObject("popup")
                    ?.optJSONObject("multiPageMenuRenderer")
                    ?.optJSONObject("header")
                    ?.optJSONObject("activeAccountHeaderRenderer")
                if (candidate != null) {
                    header = candidate
                    break
                }
            }
        }
        if (header == null) {
            header = findObjectByKey(root, "activeAccountHeaderRenderer")
        }
        if (header == null) return null

        val name = extractRunsText(header.optJSONObject("accountName")) ?: return null
        val handle = extractRunsText(header.optJSONObject("channelHandle"))
            ?: extractRunsText(header.optJSONObject("email"))
        val avatarUrl = extractBestThumbnail(header.optJSONObject("accountPhoto"))
        return AccountInfo(
            name = name,
            handle = handle,
            avatarUrl = avatarUrl,
        )
    }

    fun parseLibraryItems(root: JSONObject, isAlbum: Boolean): List<LibraryItemRef> {
        val out = mutableListOf<LibraryItemRef>()
        val seenIds = HashSet<String>()

        fun addItem(rawBrowseId: String?, title: String?, subtitle: String?) {
            val rawId = rawBrowseId?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val normalizedId = if (isAlbum) {
                if (rawId.startsWith("MPREb_") || rawId.startsWith("OLAK5uy_")) rawId else return
            } else {
                val stripped = rawId.removePrefix("VL")
                if (stripped.isEmpty() ||
                    stripped == "LM" ||
                    stripped == "SE" ||
                    stripped.startsWith("FEmusic_") ||
                    stripped.startsWith("UC")
                ) {
                    return
                }
                stripped
            }
            if (seenIds.add(normalizedId)) {
                out += LibraryItemRef(
                    id = normalizedId,
                    title = cleanTitle,
                    subtitle = subtitle?.trim()?.takeIf { it.isNotEmpty() },
                    isAlbum = isAlbum,
                )
            }
        }

        fun scanItemsArray(items: JSONArray?) {
            if (items == null) return
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                entry.optJSONObject("musicTwoRowItemRenderer")?.let { twoRow ->
                    val browseId = twoRow.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId")
                    val title = extractRunsText(twoRow.optJSONObject("title"))
                    val subtitle = extractRunsText(twoRow.optJSONObject("subtitle"))
                    addItem(browseId, title, subtitle)
                }
                entry.optJSONObject("musicResponsiveListItemRenderer")?.let { listItem ->
                    val browseId = listItem.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId")
                    val title = extractFlexColumnText(listItem, 0)
                    val subtitle = extractFlexColumnText(listItem, 1)
                    addItem(browseId, title, subtitle)
                }
            }
        }

        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs") ?: return out

        for (t in 0 until tabs.length()) {
            val sections = tabs.optJSONObject(t)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: continue
            for (s in 0 until sections.length()) {
                val section = sections.optJSONObject(s) ?: continue
                scanItemsArray(section.optJSONObject("gridRenderer")?.optJSONArray("items"))
                scanItemsArray(section.optJSONObject("musicCarouselShelfRenderer")?.optJSONArray("contents"))
                scanItemsArray(section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents"))
                section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")?.let { inner ->
                    for (k in 0 until inner.length()) {
                        val innerObj = inner.optJSONObject(k) ?: continue
                        scanItemsArray(innerObj.optJSONObject("gridRenderer")?.optJSONArray("items"))
                        scanItemsArray(innerObj.optJSONObject("musicShelfRenderer")?.optJSONArray("contents"))
                    }
                }
            }
        }
        return out
    }

    private fun findObjectByKey(node: Any?, targetKey: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(targetKey)?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    findObjectByKey(node.opt(key), targetKey)?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findObjectByKey(node.opt(i), targetKey)?.let { return it }
                }
            }
        }
        return null
    }

    fun parseSearch(root: JSONObject, kind: NetKind): List<NetResult> {
        val out = mutableListOf<NetResult>()
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs") ?: return out

        for (t in 0 until tabs.length()) {
            val tabRenderer = tabs.optJSONObject(t)?.optJSONObject("tabRenderer") ?: continue
            val sections = tabRenderer.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: continue

            for (s in 0 until sections.length()) {
                val section = sections.optJSONObject(s) ?: continue
                val shelf = section.optJSONObject("musicShelfRenderer") ?: continue
                val items = shelf.optJSONArray("contents") ?: continue

                for (i in 0 until items.length()) {
                    val renderer = items.optJSONObject(i)
                        ?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val parsed = parseSearchItem(renderer, kind) ?: continue
                    out += parsed
                }
            }
        }
        return out
    }

    private fun parseSearchItem(renderer: JSONObject, kind: NetKind): NetResult? {
        val title = extractFlexColumnText(renderer, 0) ?: return null
        val thumbnail = extractBestThumbnail(renderer.optJSONObject("thumbnail"))
        val subtitleRuns = extractFlexColumnRuns(renderer, 1)
        val subtitleGroups = splitRunsByBullet(subtitleRuns)

        return when (kind) {
            NetKind.SONGS -> {
                val videoId = extractVideoId(renderer) ?: return null
                val artist = extractArtistFromGroups(subtitleGroups)
                val artistId = extractArtistIdFromGroups(subtitleGroups)
                val album = extractAlbumFromGroups(subtitleGroups)
                val albumId = extractAlbumIdFromGroups(subtitleGroups)
                val durationMs = extractDurationMs(renderer, subtitleGroups)
                val cover = thumbnail ?: defaultVideoThumb(videoId)
                val explicit = extractExplicitBadge(renderer)
                NetResult.Song(
                    NetTrack(
                        uri = NetUris.of(SCHEME, videoId),
                        title = title,
                        artist = artist,
                        durationMs = durationMs,
                        thumbnail = cover,
                        album = album,
                        artistId = artistId,
                        albumId = albumId,
                        explicit = explicit,
                    ),
                )
            }

            NetKind.ARTISTS -> {
                val browseId = renderer.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint")
                    ?.optString("browseId")
                    ?.takeIf { it.isNotBlank() } ?: return null
                val caption = joinGroupsCaption(subtitleGroups, skipTypeLabel = true)
                NetResult.Artist(
                    id = browseId,
                    name = title,
                    caption = caption,
                    thumbnail = thumbnail,
                )
            }

            NetKind.ALBUMS -> {
                val browseId = renderer.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint")
                    ?.optString("browseId")
                    ?.takeIf { it.isNotBlank() } ?: return null
                val caption = joinGroupsCaption(subtitleGroups, skipTypeLabel = false)
                NetResult.Album(
                    id = browseId,
                    title = title,
                    caption = caption,
                    thumbnail = thumbnail,
                )
            }

            NetKind.PLAYLISTS -> {
                val browseId = renderer.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint")
                    ?.optString("browseId")
                    ?.takeIf { it.isNotBlank() } ?: return null
                val playlistId = browseId.removePrefix("VL")
                val caption = joinGroupsCaption(subtitleGroups, skipTypeLabel = true)
                NetResult.Playlist(
                    id = playlistId,
                    title = title,
                    caption = caption,
                    thumbnail = thumbnail,
                )
            }
        }
    }

    fun parsePlaylistPage(root: JSONObject, fallbackId: String): PlaylistPageResult {
        val header = findHeaderRenderer(root)
        val title = header?.let { extractRunsText(it.optJSONObject("title")) }
            ?: root.optJSONObject("microformat")
                ?.optJSONObject("microformatDataRenderer")
                ?.optString("title")
                ?.takeIf { it.isNotBlank() }
            ?: fallbackId

        val author = header?.let { extractHeaderAuthor(it) }

        val tracks = mutableListOf<NetTrack>()
        var continuation: String? = null

        for (shelf in findTrackShelves(root)) {
            val contents = shelf.optJSONArray("contents")
            if (contents != null) {
                parseTrackArray(contents, defaultArtist = null, defaultAlbum = null, defaultThumb = null, out = tracks)
            }
            if (continuation == null) {
                continuation = extractContinuation(shelf)
            }
        }

        if (continuation == null) {
            continuation = findSectionContinuation(root)
        }

        return PlaylistPageResult(
            title = title,
            author = author,
            tracks = tracks,
            continuation = continuation,
        )
    }

    fun parsePlaylistContinuation(root: JSONObject): ContinuationResult {
        val tracks = mutableListOf<NetTrack>()
        var continuation: String? = null

        val contContents = root.optJSONObject("continuationContents")
        val shelfCont = contContents?.optJSONObject("musicPlaylistShelfContinuation")
            ?: contContents?.optJSONObject("musicShelfContinuation")
            ?: contContents?.optJSONObject("sectionListContinuation")

        if (shelfCont != null) {
            shelfCont.optJSONArray("contents")?.let { contents ->
                parseTrackArray(contents, defaultArtist = null, defaultAlbum = null, defaultThumb = null, out = tracks)
            }
            continuation = extractContinuation(shelfCont)
        }

        val actions = root.optJSONArray("onResponseReceivedActions")
        if (actions != null) {
            for (i in 0 until actions.length()) {
                val items = actions.optJSONObject(i)
                    ?.optJSONObject("appendContinuationItemsAction")
                    ?.optJSONArray("continuationItems") ?: continue
                parseTrackArray(items, defaultArtist = null, defaultAlbum = null, defaultThumb = null, out = tracks)
                if (continuation == null) {
                    continuation = extractContinuationFromItems(items)
                }
            }
        }

        return ContinuationResult(tracks = tracks, continuation = continuation)
    }

    fun parseAlbumPage(root: JSONObject, albumId: String): NetList {
        val header = findHeaderRenderer(root)
        val title = header?.let { extractRunsText(it.optJSONObject("title")) }
            ?: root.optJSONObject("microformat")
                ?.optJSONObject("microformatDataRenderer")
                ?.optString("title")
                ?.takeIf { it.isNotBlank() }
            ?: albumId

        val author = header?.let { extractHeaderAuthor(it) }
        val albumYear = header?.let { extractHeaderYear(it) } ?: 0
        val albumThumb = header?.let { extractBestThumbnail(it.optJSONObject("thumbnail")) }
            ?: extractBestThumbnail(root.optJSONObject("background"))

        val rawTracks = mutableListOf<NetTrack>()
        for (shelf in findTrackShelves(root)) {
            val contents = shelf.optJSONArray("contents") ?: continue
            parseTrackArray(
                contents = contents,
                defaultArtist = author,
                defaultAlbum = title,
                defaultThumb = albumThumb,
                out = rawTracks,
            )
        }
        val tracks = rawTracks.mapIndexed { idx, track ->
            track.copy(
                albumId = track.albumId ?: albumId,
                year = if (track.year in 1000..9999) track.year else albumYear,
                trackNumber = idx + 1,
            )
        }

        return NetList(
            id = albumId,
            title = title,
            author = author,
            tracks = tracks,
            kind = NetList.Kind.ALBUM,
        )
    }

    fun parseArtistPage(root: JSONObject, artistId: String): NetArtist {
        val header = root.optJSONObject("header")?.let { h ->
            h.optJSONObject("musicImmersiveHeaderRenderer")
                ?: h.optJSONObject("musicVisualHeaderRenderer")
                ?: h.optJSONObject("musicHeaderRenderer")
        }
        val name = header?.let { extractRunsText(it.optJSONObject("title")) }
            ?: root.optJSONObject("microformat")
                ?.optJSONObject("microformatDataRenderer")
                ?.optString("title")
                ?.takeIf { it.isNotBlank() }
            ?: artistId
        val thumbnail = header?.let {
            extractBestThumbnail(it.optJSONObject("thumbnail"))
                ?: extractBestThumbnail(it.optJSONObject("foregroundThumbnail"))
        }
        var description = header?.let { extractRunsText(it.optJSONObject("description")) }

        val songs = mutableListOf<NetTrack>()
        var allSongsId: String? = null
        val albums = mutableListOf<NetResult.Album>()
        val related = mutableListOf<NetResult.Artist>()

        val sections = findMainSections(root)
        for (i in 0 until sections.length()) {
            val section = sections.optJSONObject(i) ?: continue

            if (description.isNullOrBlank()) {
                section.optJSONObject("musicDescriptionShelfRenderer")?.let { descShelf ->
                    description = extractRunsText(descShelf.optJSONObject("description"))
                }
            }

            section.optJSONObject("musicShelfRenderer")?.let { shelf ->
                val contents = shelf.optJSONArray("contents")
                if (contents != null) {
                    parseTrackArray(
                        contents = contents,
                        defaultArtist = name,
                        defaultAlbum = null,
                        defaultThumb = null,
                        out = songs,
                    )
                }
                if (allSongsId == null) {
                    allSongsId = shelf.optJSONObject("bottomEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId")
                        ?.takeIf { it.isNotBlank() }
                        ?.removePrefix("VL")
                        ?: shelf.optJSONObject("title")
                            ?.optJSONArray("runs")
                            ?.optJSONObject(0)
                            ?.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("browseId")
                            ?.takeIf { it.isNotBlank() }
                            ?.removePrefix("VL")
                }
            }

            section.optJSONObject("musicCarouselShelfRenderer")?.let { carousel ->
                val items = carousel.optJSONArray("contents") ?: return@let
                for (j in 0 until items.length()) {
                    val twoRow = items.optJSONObject(j)
                        ?.optJSONObject("musicTwoRowItemRenderer") ?: continue
                    val navBrowse = twoRow.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint") ?: continue
                    val browseId = navBrowse.optString("browseId").takeIf { it.isNotBlank() } ?: continue
                    val pageType = navBrowse.optJSONObject("browseEndpointContextSupportedConfigs")
                        ?.optJSONObject("browseEndpointContextMusicConfig")
                        ?.optString("pageType")
                        .orEmpty()
                    if (browseId.startsWith("MPREb_") || pageType == "MUSIC_PAGE_TYPE_ALBUM") {
                        val albumTitle = extractRunsText(twoRow.optJSONObject("title")) ?: continue
                        val caption = extractRunsText(twoRow.optJSONObject("subtitle"))
                        val albumThumb = extractBestThumbnail(twoRow.optJSONObject("thumbnailRenderer"))
                        albums += NetResult.Album(
                            id = browseId,
                            title = albumTitle,
                            caption = caption,
                            thumbnail = albumThumb,
                        )
                    } else if (
                        browseId != artistId &&
                        (pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC"))
                    ) {
                        val relatedName = extractRunsText(twoRow.optJSONObject("title")) ?: continue
                        val caption = extractRunsText(twoRow.optJSONObject("subtitle"))
                        val relatedThumb = extractBestThumbnail(twoRow.optJSONObject("thumbnailRenderer"))
                        related += NetResult.Artist(
                            id = browseId,
                            name = relatedName,
                            caption = caption,
                            thumbnail = relatedThumb,
                        )
                    }
                }
            }
        }

        if (description.isNullOrBlank()) {
            description = root.optJSONObject("microformat")
                ?.optJSONObject("microformatDataRenderer")
                ?.optString("description")
                ?.takeIf { it.isNotBlank() }
        }

        return NetArtist(
            id = artistId,
            name = name,
            thumbnail = thumbnail,
            songs = songs,
            allSongs = allSongsId,
            albums = albums.distinctBy { it.id },
            description = cleanArtistDescription(description),
            related = related.distinctBy { it.id }.take(30),
        )
    }

    internal fun cleanArtistDescription(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val normalized = trimmed
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        return normalized.take(2_000).takeIf { it.isNotBlank() }
    }

    fun parseNextSimilar(root: JSONObject, seedVideoId: String): List<NetTrack> =
        parseNextRadioPage(root, seedVideoId).tracks

    fun parseNextRadioPage(root: JSONObject, seedVideoId: String): NextRadioPageResult {
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs")
            ?: return NextRadioPageResult(emptyList(), null, null, null, null)

        var relatedBrowseId: String? = null
        for (i in 0 until tabs.length()) {
            val bid = tabs.optJSONObject(i)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("endpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId")
                ?.takeIf { it.startsWith("MPTRt_") }
            if (bid != null) {
                relatedBrowseId = bid
                break
            }
        }

        val panel = tabs.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicQueueRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("playlistPanelRenderer")
            ?: return NextRadioPageResult(emptyList(), null, null, relatedBrowseId, null)

        val contents = panel.optJSONArray("contents")
        val (tracks, automix) = if (contents != null) {
            parsePanelContents(contents, seedVideoId)
        } else {
            emptyList<NetTrack>() to null
        }

        return NextRadioPageResult(
            tracks = tracks,
            continuation = extractNextRadioContinuation(panel),
            automix = automix,
            relatedBrowseId = relatedBrowseId,
            seedTrack = parseNextCurrentTrack(root, seedVideoId),
        )
    }

    fun parseNextRadioContinuation(root: JSONObject, seedVideoId: String): ContinuationResult {
        val panel = root.optJSONObject("continuationContents")
            ?.optJSONObject("playlistPanelContinuation")
            ?: return ContinuationResult(emptyList(), null)

        val contents = panel.optJSONArray("contents")
        val tracks = if (contents != null) {
            parsePanelContents(contents, seedVideoId).first
        } else {
            emptyList()
        }
        return ContinuationResult(
            tracks = tracks,
            continuation = extractNextRadioContinuation(panel),
        )
    }

    fun parseRelatedSongs(
        root: JSONObject,
        seedVideoId: String,
        maxTracks: Int = 30,
    ): List<NetTrack> {
        val out = mutableListOf<NetTrack>()
        val seen = HashSet<String>()
        seen += NetUris.of(SCHEME, seedVideoId)

        val sections = root.optJSONObject("contents")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
            ?.takeIf { it.length() > 0 }
            ?: findMainSections(root)

        for (i in 0 until sections.length()) {
            if (out.size >= maxTracks) break
            val section = sections.optJSONObject(i) ?: continue
            val contents = section.optJSONObject("musicCarouselShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until contents.length()) {
                if (out.size >= maxTracks) break
                val item = contents.optJSONObject(j) ?: continue
                val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                val track = parseResponsiveTrack(
                    renderer = renderer,
                    defaultArtist = null,
                    defaultAlbum = null,
                    defaultThumb = null,
                ) ?: continue
                if (seen.add(track.uri)) {
                    out += track
                }
            }
        }
        return out
    }

    private fun parsePanelContents(
        contents: JSONArray,
        seedVideoId: String,
    ): Pair<List<NetTrack>, AutomixRef?> {
        val out = mutableListOf<NetTrack>()
        var automix: AutomixRef? = null
        val seen = HashSet<String>()
        seen += seedVideoId

        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            if (automix == null) {
                val automixEp = item.optJSONObject("automixPreviewVideoRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("automixPlaylistVideoRenderer")
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchPlaylistEndpoint")
                val plId = automixEp?.optString("playlistId")?.takeIf { it.isNotBlank() }
                if (plId != null) {
                    automix = AutomixRef(
                        playlistId = plId,
                        params = automixEp.optString("params").takeIf { it.isNotBlank() },
                    )
                }
            }

            val videoRenderer = resolvePanelVideoRenderer(item) ?: continue

            val videoId = videoRenderer.optString("videoId").takeIf { it.isNotBlank() } ?: continue
            if (!seen.add(videoId)) continue

            val title = extractRunsText(videoRenderer.optJSONObject("title")) ?: continue
            val bylineRuns = videoRenderer.optJSONObject("longBylineText")?.optJSONArray("runs")
                ?: videoRenderer.optJSONObject("shortBylineText")?.optJSONArray("runs")
            val bylineGroups = splitRunsByBullet(bylineRuns)
            val artist = extractArtistFromGroups(bylineGroups)
            val artistId = extractArtistIdFromGroups(bylineGroups)
            val album = extractAlbumFromGroups(bylineGroups)
            val albumId = extractAlbumIdFromGroups(bylineGroups)
            val year = extractYearFromGroups(bylineGroups)
            val durationMs = extractRunsText(videoRenderer.optJSONObject("lengthText"))
                ?.let(::parseDurationMs) ?: 0L
            val thumb = extractBestThumbnail(videoRenderer.optJSONObject("thumbnail"))
                ?: defaultVideoThumb(videoId)
            val explicit = extractExplicitBadge(videoRenderer)

            out += NetTrack(
                uri = NetUris.of(SCHEME, videoId),
                title = title,
                artist = artist,
                durationMs = durationMs,
                thumbnail = thumb,
                album = album,
                artistId = artistId,
                albumId = albumId,
                year = year,
                explicit = explicit,
            )
        }
        return out to automix
    }

    private fun extractNextRadioContinuation(container: JSONObject): String? {
        val continuations = container.optJSONArray("continuations") ?: return null
        for (i in 0 until continuations.length()) {
            val item = continuations.optJSONObject(i) ?: continue
            val token = item.optJSONObject("nextRadioContinuationData")?.optString("continuation")
                ?.takeIf { it.isNotBlank() }
                ?: item.optJSONObject("nextContinuationData")?.optString("continuation")
                    ?.takeIf { it.isNotBlank() }
            if (token != null) return token
        }
        return null
    }

    fun parseHomeFeed(root: JSONObject, maxTracks: Int = 60): List<NetTrack> =
        parseHomeFeedPage(root, maxTracks).tracks

    fun parseHomeFeedPage(root: JSONObject, maxTracks: Int = 60): HomeFeedPageResult {
        val out = mutableListOf<NetTrack>()
        val seen = HashSet<String>()
        val sections = findMainSections(root).takeIf { it.length() > 0 }
            ?: root.optJSONObject("continuationContents")
                ?.optJSONObject("sectionListContinuation")
                ?.optJSONArray("contents")
            ?: JSONArray()

        for (i in 0 until sections.length()) {
            if (out.size >= maxTracks) break
            val section = sections.optJSONObject(i) ?: continue
            val contents = section.optJSONObject("musicCarouselShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("musicPlaylistShelfRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until contents.length()) {
                if (out.size >= maxTracks) break
                val item = contents.optJSONObject(j) ?: continue
                val track = item.optJSONObject("musicResponsiveListItemRenderer")
                    ?.let { parseResponsiveTrack(it, defaultArtist = null, defaultAlbum = null, defaultThumb = null) }
                    ?: item.optJSONObject("musicTwoRowItemRenderer")
                        ?.let(::parseTwoRowTrack)
                    ?: continue
                if (seen.add(track.uri)) {
                    out += track
                }
            }
        }
        val continuation = findSectionContinuation(root)
            ?: root.optJSONObject("continuationContents")
                ?.optJSONObject("sectionListContinuation")
                ?.let(::extractContinuation)
        return HomeFeedPageResult(tracks = out, continuation = continuation)
    }

    fun parseNextCurrentTrack(root: JSONObject, videoId: String): NetTrack? {
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs") ?: return null
        val panel = tabs.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicQueueRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("playlistPanelRenderer") ?: return null
        val contents = panel.optJSONArray("contents") ?: return null

        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            val videoRenderer = resolvePanelVideoRenderer(item) ?: continue
            val itemVideoId = videoRenderer.optString("videoId").takeIf { it.isNotBlank() } ?: continue
            if (itemVideoId != videoId) continue

            val title = extractRunsText(videoRenderer.optJSONObject("title")) ?: return null
            val bylineRuns = videoRenderer.optJSONObject("longBylineText")?.optJSONArray("runs")
                ?: videoRenderer.optJSONObject("shortBylineText")?.optJSONArray("runs")
            val bylineGroups = splitRunsByBullet(bylineRuns)
            val artist = extractArtistFromGroups(bylineGroups)
            val artistId = extractArtistIdFromGroups(bylineGroups)
            val album = extractAlbumFromGroups(bylineGroups)
            val albumId = extractAlbumIdFromGroups(bylineGroups)
            val year = extractYearFromGroups(bylineGroups)
            val durationMs = extractRunsText(videoRenderer.optJSONObject("lengthText"))
                ?.let(::parseDurationMs) ?: 0L
            val thumb = extractBestThumbnail(videoRenderer.optJSONObject("thumbnail"))
                ?: defaultVideoThumb(videoId)
            val explicit = extractExplicitBadge(videoRenderer)

            return NetTrack(
                uri = NetUris.of(SCHEME, videoId),
                title = title,
                artist = artist,
                durationMs = durationMs,
                thumbnail = thumb,
                album = album,
                artistId = artistId,
                albumId = albumId,
                year = year,
                explicit = explicit,
            )
        }
        return null
    }

    fun parseOfficialMusicVideo(root: JSONObject, seedVideoId: String): OfficialVideoRef? {
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs") ?: return null
        val panel = tabs.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicQueueRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("playlistPanelRenderer") ?: return null
        val contents = panel.optJSONArray("contents") ?: return null

        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            val direct = item.optJSONObject("playlistPanelVideoRenderer")
            if (direct != null) {
                val vid = direct.optString("videoId")
                val videoType = extractMusicVideoType(direct)
                // If the user is already playing a video item (OMV or UGC live performance, i.e. not audio-only ATV),
                // return the video itself directly.
                if (vid == seedVideoId && (videoType == MUSIC_VIDEO_TYPE_OMV || videoType == MUSIC_VIDEO_TYPE_UGC)) {
                    return toOfficialVideoRef(direct, vid)
                }
                continue
            }
            val wrapper = item.optJSONObject("playlistPanelVideoWrapperRenderer") ?: continue
            val primary = wrapper.optJSONObject("primaryRenderer")
                ?.optJSONObject("playlistPanelVideoRenderer")
            val counterparts = buildList {
                val arr = wrapper.optJSONArray("counterpart") ?: return@buildList
                for (j in 0 until arr.length()) {
                    arr.optJSONObject(j)
                        ?.optJSONObject("counterpartRenderer")
                        ?.optJSONObject("playlistPanelVideoRenderer")
                        ?.let { add(it) }
                }
            }
            val allRenderers = listOfNotNull(primary) + counterparts
            if (allRenderers.none { it.optString("videoId") == seedVideoId }) continue
            val omv = allRenderers.firstOrNull { extractMusicVideoType(it) == MUSIC_VIDEO_TYPE_OMV }
            if (omv != null) {
                val omvId = omv.optString("videoId").takeIf { it.isNotBlank() } ?: return null
                return toOfficialVideoRef(omv, omvId)
            }
            val selfVideo = allRenderers.firstOrNull {
                it.optString("videoId") == seedVideoId && extractMusicVideoType(it) == MUSIC_VIDEO_TYPE_UGC
            } ?: return null
            return toOfficialVideoRef(selfVideo, seedVideoId)
        }
        return null
    }

    private fun toOfficialVideoRef(renderer: JSONObject, videoId: String): OfficialVideoRef {
        val title = extractRunsText(renderer.optJSONObject("title")) ?: videoId
        val durationMs = extractRunsText(renderer.optJSONObject("lengthText"))
            ?.let(::parseDurationMs) ?: 0L
        val thumb = extractBestThumbnail(renderer.optJSONObject("thumbnail"))
            ?: defaultVideoThumb(videoId)
        return OfficialVideoRef(
            videoId = videoId,
            title = title,
            durationMs = durationMs,
            thumbnail = thumb,
        )
    }

    /**
     * Fallback finder for an artist's own Official Music Video (`MUSIC_VIDEO_TYPE_OMV`)
     * from a YouTube Music Videos search response. Strictly requires `OMV` type, a matching
     * song title, AND a matching artist id or normalized artist name so unrelated videos
     * (e.g. another song by the same artist) or fan uploads are ignored.
     */
    fun parseOfficialMusicVideoFromSearch(
        root: JSONObject,
        expectedTitle: String,
        expectedArtist: String?,
        expectedArtistId: String?,
    ): OfficialVideoRef? {
        val expectedTokens = normalizeTitleTokens(expectedTitle)
        if (expectedTokens.isEmpty()) return null
        val normExpectedArtist = expectedArtist?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (expectedArtistId.isNullOrBlank() && normExpectedArtist == null) return null

        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs") ?: return null

        for (t in 0 until tabs.length()) {
            val sections = tabs.optJSONObject(t)?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: continue
            for (s in 0 until sections.length()) {
                val items = sections.optJSONObject(s)
                    ?.optJSONObject("musicShelfRenderer")
                    ?.optJSONArray("contents") ?: continue
                for (i in 0 until items.length()) {
                    val renderer = items.optJSONObject(i)
                        ?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val videoType = extractResponsiveMusicVideoType(renderer)
                    if (videoType != MUSIC_VIDEO_TYPE_OMV) continue
                    val videoId = extractVideoId(renderer) ?: continue
                    val title = extractFlexColumnText(renderer, 0) ?: continue
                    if (!titlesMatch(expectedTokens, title)) continue

                    val subtitleRuns = extractFlexColumnRuns(renderer, 1)
                    val subtitleGroups = splitRunsByBullet(subtitleRuns)
                    val itemArtistId = extractArtistIdFromGroups(subtitleGroups)
                    val itemArtist = extractArtistFromGroups(subtitleGroups)?.trim()?.lowercase()

                    val artistMatches = (!expectedArtistId.isNullOrBlank() && itemArtistId == expectedArtistId) ||
                        (normExpectedArtist != null && itemArtist != null &&
                            (itemArtist == normExpectedArtist || itemArtist.contains(normExpectedArtist) || normExpectedArtist.contains(itemArtist)))
                    if (!artistMatches) continue

                    val durationMs = extractDurationMs(renderer, subtitleGroups)
                    val thumb = extractBestThumbnail(renderer.optJSONObject("thumbnail"))
                        ?: defaultVideoThumb(videoId)
                    return OfficialVideoRef(
                        videoId = videoId,
                        title = title,
                        durationMs = durationMs,
                        thumbnail = thumb,
                    )
                }
            }
        }
        return null
    }

    internal fun titlesMatch(expectedTokens: Set<String>, candidateTitle: String): Boolean {
        if (expectedTokens.isEmpty()) return false
        val candidateTokens = normalizeTitleTokens(candidateTitle)
        if (candidateTokens.isEmpty()) return false
        val matched = expectedTokens.count { it in candidateTokens }
        return if (expectedTokens.size <= 2) {
            matched == expectedTokens.size
        } else {
            matched * 100 / expectedTokens.size >= 70
        }
    }

    private fun normalizeTitleTokens(raw: String): Set<String> {
        val stripped = raw
            .replace(Regex("""\([^)]*\)"""), " ")
            .replace(Regex("""\[[^\]]*]"""), " ")
            .lowercase()
        return Regex("""[\p{L}\p{N}]+""")
            .findAll(stripped)
            .map { it.value }
            .filter { it.length >= 2 || it.any { ch -> ch.code > 127 } }
            .filterNot { it in TITLE_NOISE_WORDS }
            .toSet()
    }

    private fun extractResponsiveMusicVideoType(renderer: JSONObject): String? {
        renderer.optJSONObject("overlay")
            ?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicPlayButtonRenderer")
            ?.optJSONObject("playNavigationEndpoint")
            ?.optJSONObject("watchEndpoint")
            ?.optJSONObject("watchEndpointMusicSupportedConfigs")
            ?.optJSONObject("watchEndpointMusicConfig")
            ?.optString("musicVideoType")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        val col0Runs = extractFlexColumnRuns(renderer, 0)
        if (col0Runs != null) {
            for (i in 0 until col0Runs.length()) {
                col0Runs.optJSONObject(i)
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optJSONObject("watchEndpointMusicSupportedConfigs")
                    ?.optJSONObject("watchEndpointMusicConfig")
                    ?.optString("musicVideoType")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it }
            }
        }
        return extractMusicVideoType(renderer)
    }

    fun parseLyricsBrowseId(nextRoot: JSONObject): String? {
        val tabs = nextRoot.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs") ?: return null

        for (i in 0 until tabs.length()) {
            val browseId = tabs.optJSONObject(i)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("endpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId")
                ?.takeIf { it.isNotBlank() }
                ?: continue
            if (browseId.startsWith("MPLYt_")) return browseId
        }
        return null
    }

    fun parseLyrics(browseRoot: JSONObject): NetLyrics? {
        // 1. Prefer timed / synced LRC lyrics (returned by ANDROID_MUSIC timedLyricsModel)
        findTimedLyricsData(browseRoot)?.let { timed ->
            val lrc = formatTimedLyricsToLrc(timed.first)
            if (lrc.isNotBlank()) {
                return NetLyrics(text = lrc, credit = timed.second)
            }
        }

        // 2. Fallback to plain-text lyrics (musicDescriptionShelfRenderer)
        val sections = findMainSections(browseRoot)
        for (i in 0 until sections.length()) {
            val desc = sections.optJSONObject(i)
                ?.optJSONObject("musicDescriptionShelfRenderer") ?: continue
            val text = extractRunsText(desc.optJSONObject("description")) ?: continue
            val credit = extractRunsText(desc.optJSONObject("footer"))
            return NetLyrics(text = text, credit = credit)
        }
        return null
    }

    fun parsePlayerTrack(root: JSONObject, videoId: String): NetTrack? {
        val details = root.optJSONObject("videoDetails") ?: return null
        val title = details.optString("title").takeIf { it.isNotBlank() } ?: return null
        val author = details.optString("author")
            .removeSuffix(" - Topic")
            .trim()
            .takeIf { it.isNotBlank() }
        val channelId = details.optString("channelId").takeIf { it.startsWith("UC") }
        val durationMs = details.optString("lengthSeconds").toLongOrNull()?.times(1000L) ?: 0L
        val thumb = extractBestThumbnail(details.optJSONObject("thumbnail"))
            ?: defaultVideoThumb(videoId)
        val micro = root.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
        val year = (micro?.optString("publishDate").orEmpty().ifBlank { micro?.optString("uploadDate").orEmpty() })
            .take(4)
            .toIntOrNull()
            ?.takeIf { it in 1000..9999 }
            ?: 0
        return NetTrack(
            uri = NetUris.of(SCHEME, videoId),
            title = title,
            artist = author,
            durationMs = durationMs,
            thumbnail = thumb,
            album = null,
            artistId = channelId,
            year = year,
        )
    }

    // ---- Internal helpers ----

    /**
     * Resolves a playlist panel item, preferring an official studio audio track
     * (`MUSIC_VIDEO_TYPE_ATV`) counterpart over a music video (`MUSIC_VIDEO_TYPE_OMV`)
     * so playback duration and lyric sync match studio releases instead of video intros.
     */
    private fun resolvePanelVideoRenderer(item: JSONObject): JSONObject? {
        item.optJSONObject("playlistPanelVideoRenderer")?.let { return it }
        val wrapper = item.optJSONObject("playlistPanelVideoWrapperRenderer") ?: return null
        val primary = wrapper.optJSONObject("primaryRenderer")
            ?.optJSONObject("playlistPanelVideoRenderer")
        if (primary != null && extractMusicVideoType(primary) == MUSIC_VIDEO_TYPE_ATV) {
            return primary
        }
        val counterparts = wrapper.optJSONArray("counterpart")
        if (counterparts != null) {
            for (j in 0 until counterparts.length()) {
                val candidate = counterparts.optJSONObject(j)
                    ?.optJSONObject("counterpartRenderer")
                    ?.optJSONObject("playlistPanelVideoRenderer")
                    ?: continue
                if (extractMusicVideoType(candidate) == MUSIC_VIDEO_TYPE_ATV) {
                    return candidate
                }
            }
        }
        return primary
    }

    private fun extractMusicVideoType(videoRenderer: JSONObject): String? =
        videoRenderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("watchEndpoint")
            ?.optJSONObject("watchEndpointMusicSupportedConfigs")
            ?.optJSONObject("watchEndpointMusicConfig")
            ?.optString("musicVideoType")
            ?.takeIf { it.isNotBlank() }

    private fun parseTrackArray(
        contents: JSONArray,
        defaultArtist: String?,
        defaultAlbum: String?,
        defaultThumb: String?,
        out: MutableList<NetTrack>,
    ) {
        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
            parseResponsiveTrack(renderer, defaultArtist, defaultAlbum, defaultThumb)?.let { out += it }
        }
    }

    private fun parseResponsiveTrack(
        renderer: JSONObject,
        defaultArtist: String?,
        defaultAlbum: String?,
        defaultThumb: String?,
    ): NetTrack? {
        val videoId = extractVideoId(renderer) ?: return null
        val title = extractFlexColumnText(renderer, 0) ?: return null
        val col1Runs = extractFlexColumnRuns(renderer, 1)
        val col1Groups = splitRunsByBullet(col1Runs)
        val col2Runs = extractFlexColumnRuns(renderer, 2)
        val col2Groups = splitRunsByBullet(col2Runs)
        val col2Text = extractFlexColumnText(renderer, 2)

        val artist = extractArtistFromGroups(col1Groups) ?: defaultArtist
        val artistId = extractArtistIdFromGroups(col1Groups)
        val album = defaultAlbum
            ?: col2Text?.takeIf { it.isNotBlank() && parseDurationMs(it) == 0L }
            ?: extractAlbumFromGroups(col1Groups)
        val albumId = extractAlbumIdFromGroups(col2Groups) ?: extractAlbumIdFromGroups(col1Groups)
        val durationMs = extractDurationMs(renderer, col1Groups)
        val thumb = extractBestThumbnail(renderer.optJSONObject("thumbnail"))
            ?: defaultThumb
            ?: defaultVideoThumb(videoId)
        val explicit = extractExplicitBadge(renderer)

        return NetTrack(
            uri = NetUris.of(SCHEME, videoId),
            title = title,
            artist = artist,
            durationMs = durationMs,
            thumbnail = thumb,
            album = album,
            artistId = artistId,
            albumId = albumId,
            explicit = explicit,
        )
    }

    private fun parseTwoRowTrack(twoRow: JSONObject): NetTrack? {
        val videoId = twoRow.optJSONObject("navigationEndpoint")
            ?.optJSONObject("watchEndpoint")
            ?.optString("videoId")
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val title = extractRunsText(twoRow.optJSONObject("title")) ?: return null
        val subtitleRuns = twoRow.optJSONObject("subtitle")?.optJSONArray("runs")
        val subtitleGroups = splitRunsByBullet(subtitleRuns)
        val artist = extractArtistFromGroups(subtitleGroups)
        val artistId = extractArtistIdFromGroups(subtitleGroups)
        val album = extractAlbumFromGroups(subtitleGroups)
        val albumId = extractAlbumIdFromGroups(subtitleGroups)
        val thumb = extractBestThumbnail(twoRow.optJSONObject("thumbnailRenderer"))
            ?: defaultVideoThumb(videoId)
        val explicit = extractExplicitBadge(twoRow)
        return NetTrack(
            uri = NetUris.of(SCHEME, videoId),
            title = title,
            artist = artist,
            durationMs = 0L,
            thumbnail = thumb,
            album = album,
            artistId = artistId,
            albumId = albumId,
            explicit = explicit,
        )
    }

    private fun findHeaderRenderer(root: JSONObject): JSONObject? {
        val twoCol = root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")
        if (twoCol != null) {
            val tabs = twoCol.optJSONArray("tabs")
            val section0 = tabs?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?.optJSONObject(0)
            section0?.optJSONObject("musicResponsiveHeaderRenderer")?.let { return it }
            section0?.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")
                ?.optJSONObject("header")
                ?.optJSONObject("musicResponsiveHeaderRenderer")
                ?.let { return it }
        }
        val header = root.optJSONObject("header") ?: return null
        return header.optJSONObject("musicResponsiveHeaderRenderer")
            ?: header.optJSONObject("musicDetailHeaderRenderer")
            ?: header.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")
                ?.optJSONObject("header")
                ?.optJSONObject("musicDetailHeaderRenderer")
            ?: header.optJSONObject("musicHeaderRenderer")
    }

    private fun extractHeaderAuthor(header: JSONObject): String? {
        extractRunsText(header.optJSONObject("straplineTextOne"))?.let { return it }
        val subtitleRuns = header.optJSONObject("subtitle")?.optJSONArray("runs")
        val groups = splitRunsByBullet(subtitleRuns)
        return extractArtistFromGroups(groups)
    }

    private fun extractHeaderYear(header: JSONObject): Int {
        val subtitleRuns = header.optJSONObject("subtitle")?.optJSONArray("runs")
        val year = extractYearFromGroups(splitRunsByBullet(subtitleRuns))
        if (year in 1000..9999) return year
        val secondSubtitleRuns = header.optJSONObject("secondSubtitle")?.optJSONArray("runs")
        return extractYearFromGroups(splitRunsByBullet(secondSubtitleRuns))
    }

    private fun extractYearFromGroups(groups: List<List<JSONObject>>): Int {
        for (group in groups) {
            val text = group.joinToString("") { it.optString("text") }.trim()
            if (text.matches(YEAR_REGEX)) {
                val parsed = text.toIntOrNull()
                if (parsed != null && parsed in 1000..9999) return parsed
            }
        }
        return 0
    }

    /**
     * Recursively locates `timedLyricsData` (and optional `sourceMessage`) inside an
     * `ANDROID_MUSIC` lyrics browse response.
     */
    private fun findTimedLyricsData(node: Any?, depth: Int = 0): Pair<JSONArray, String?>? {
        if (node == null || depth > 14) return null
        when (node) {
            is JSONObject -> {
                val arr = node.optJSONArray("timedLyricsData")
                if (arr != null && arr.length() > 0) {
                    val credit = node.optString("sourceMessage").takeIf { it.isNotBlank() }
                    return arr to credit
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    findTimedLyricsData(node.opt(key), depth + 1)?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findTimedLyricsData(node.opt(i), depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    internal fun formatTimedLyricsToLrc(timedLyricsData: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until timedLyricsData.length()) {
            val item = timedLyricsData.optJSONObject(i) ?: continue
            val line = item.optString("lyricLine").trim()
            val startMs = item.optJSONObject("cueRange")
                ?.optString("startTimeMilliseconds")
                ?.toLongOrNull()
                ?: item.optJSONObject("cueRange")
                    ?.optLong("startTimeMilliseconds", -1L)
                    ?.takeIf { it >= 0L }
                ?: continue
            val totalSec = startMs / 1000L
            val minutes = totalSec / 60L
            val seconds = totalSec % 60L
            val centis = (startMs % 1000L) / 10L
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append("[%02d:%02d.%02d]%s".format(minutes, seconds, centis, line))
        }
        return sb.toString()
    }

    private fun findMainSections(root: JSONObject): JSONArray {
        val contents = root.optJSONObject("contents") ?: return JSONArray()
        val singleCol = contents.optJSONObject("singleColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs")
            ?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
        if (singleCol != null) return singleCol

        val twoCol = contents.optJSONObject("twoColumnBrowseResultsRenderer")
            ?.optJSONObject("secondaryContents")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
        return twoCol ?: JSONArray()
    }

    private fun findTrackShelves(root: JSONObject): List<JSONObject> {
        val shelves = mutableListOf<JSONObject>()
        val sections = findMainSections(root)
        for (i in 0 until sections.length()) {
            val sec = sections.optJSONObject(i) ?: continue
            sec.optJSONObject("musicPlaylistShelfRenderer")?.let { shelves += it }
            sec.optJSONObject("musicShelfRenderer")?.let { shelves += it }
        }
        return shelves
    }

    private fun findSectionContinuation(root: JSONObject): String? {
        val contents = root.optJSONObject("contents") ?: return null
        val sectionList = contents.optJSONObject("twoColumnBrowseResultsRenderer")
            ?.optJSONObject("secondaryContents")
            ?.optJSONObject("sectionListRenderer")
            ?: contents.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
            ?: return null
        return extractContinuation(sectionList)
    }

    private fun extractContinuation(container: JSONObject): String? {
        container.optJSONArray("continuations")?.optJSONObject(0)
            ?.optJSONObject("nextContinuationData")
            ?.optString("continuation")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        container.optJSONArray("contents")?.let { items ->
            extractContinuationFromItems(items)?.let { return it }
        }
        return null
    }

    private fun extractContinuationFromItems(items: JSONArray): String? {
        for (i in items.length() - 1 downTo 0) {
            val token = items.optJSONObject(i)
                ?.optJSONObject("continuationItemRenderer")
                ?.optJSONObject("continuationEndpoint")
                ?.optJSONObject("continuationCommand")
                ?.optString("token")
                ?.takeIf { it.isNotBlank() }
            if (token != null) return token
        }
        return null
    }

    private fun extractVideoId(renderer: JSONObject): String? {
        renderer.optJSONObject("playlistItemData")
            ?.optString("videoId")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        renderer.optJSONObject("overlay")
            ?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicPlayButtonRenderer")
            ?.optJSONObject("playNavigationEndpoint")
            ?.optJSONObject("watchEndpoint")
            ?.optString("videoId")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        val col0Runs = extractFlexColumnRuns(renderer, 0)
        if (col0Runs != null) {
            for (i in 0 until col0Runs.length()) {
                col0Runs.optJSONObject(i)
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it }
            }
        }

        return renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("watchEndpoint")
            ?.optString("videoId")
            ?.takeIf { it.isNotBlank() }
    }

    private fun extractFlexColumnRuns(renderer: JSONObject, index: Int): JSONArray? =
        renderer.optJSONArray("flexColumns")
            ?.optJSONObject(index)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")

    private fun extractFlexColumnText(renderer: JSONObject, index: Int): String? =
        extractRunsText(
            renderer.optJSONArray("flexColumns")
                ?.optJSONObject(index)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text"),
        )

    private fun extractDurationMs(renderer: JSONObject, subtitleGroups: List<List<JSONObject>>): Long {
        val fixedCols = renderer.optJSONArray("fixedColumns")
        if (fixedCols != null) {
            for (i in 0 until fixedCols.length()) {
                val text = extractRunsText(
                    fixedCols.optJSONObject(i)
                        ?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                        ?.optJSONObject("text"),
                ) ?: continue
                val ms = parseDurationMs(text)
                if (ms > 0) return ms
            }
        }
        for (group in subtitleGroups.asReversed()) {
            val text = group.joinToString("") { it.optString("text") }.trim()
            val ms = parseDurationMs(text)
            if (ms > 0) return ms
        }
        return 0L
    }

    private fun extractArtistFromGroups(groups: List<List<JSONObject>>): String? {
        // First look for runs with an artist browseEndpoint
        for (group in groups) {
            val linkedArtists = group.mapNotNull { run ->
                val browse = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                val browseId = browse?.optString("browseId").orEmpty()
                val pageType = browse?.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType").orEmpty()
                if (browseId.startsWith("UC") || pageType == "MUSIC_PAGE_TYPE_ARTIST") {
                    run.optString("text").trim().takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            }
            if (linkedArtists.isNotEmpty()) return linkedArtists.joinToString(", ")
        }
        // Fallback: first non-type, non-duration, non-year, non-views group
        for (group in groups) {
            val text = group.joinToString("") { it.optString("text") }.trim()
            if (text.isEmpty()) continue
            if (isTypeLabel(text)) continue
            if (parseDurationMs(text) > 0) continue
            if (text.matches(YEAR_REGEX)) continue
            if (text.contains("plays", ignoreCase = true) || text.contains("views", ignoreCase = true)) continue
            return text
        }
        return null
    }

    private fun extractAlbumFromGroups(groups: List<List<JSONObject>>): String? {
        for (group in groups) {
            for (run in group) {
                val browse = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: continue
                val browseId = browse.optString("browseId")
                val pageType = browse.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType").orEmpty()
                if (browseId.startsWith("MPREb_") || pageType == "MUSIC_PAGE_TYPE_ALBUM") {
                    return run.optString("text").trim().takeIf { it.isNotEmpty() }
                }
            }
        }
        return null
    }

    private fun extractArtistIdFromGroups(groups: List<List<JSONObject>>): String? {
        for (group in groups) {
            for (run in group) {
                val browse = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: continue
                val browseId = browse.optString("browseId")
                val pageType = browse.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType").orEmpty()
                if (browseId.startsWith("UC") || pageType == "MUSIC_PAGE_TYPE_ARTIST") {
                    return browseId.takeIf { it.isNotBlank() }
                }
            }
        }
        return null
    }

    private fun extractAlbumIdFromGroups(groups: List<List<JSONObject>>): String? {
        for (group in groups) {
            for (run in group) {
                val browse = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: continue
                val browseId = browse.optString("browseId")
                val pageType = browse.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType").orEmpty()
                if (browseId.startsWith("MPREb_") || pageType == "MUSIC_PAGE_TYPE_ALBUM") {
                    return browseId.takeIf { it.isNotBlank() }
                }
            }
        }
        return null
    }

    private fun extractExplicitBadge(renderer: JSONObject): Boolean {
        val badges = renderer.optJSONArray("badges")
            ?: renderer.optJSONArray("subtitleBadges")
            ?: return false
        for (i in 0 until badges.length()) {
            val iconType = badges.optJSONObject(i)
                ?.optJSONObject("musicInlineBadgeRenderer")
                ?.optJSONObject("icon")
                ?.optString("iconType")
                .orEmpty()
            if (iconType == "MUSIC_EXPLICIT_BADGE") return true
        }
        return false
    }

    private fun joinGroupsCaption(groups: List<List<JSONObject>>, skipTypeLabel: Boolean): String? {
        val parts = groups.mapNotNull { group ->
            val text = group.joinToString("") { it.optString("text") }.trim()
            when {
                text.isEmpty() -> null
                skipTypeLabel && isTypeLabel(text) -> null
                else -> text
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" • ")
    }

    private fun isTypeLabel(text: String): Boolean {
        val lower = text.lowercase()
        return lower in TYPE_LABELS
    }

    private fun splitRunsByBullet(runs: JSONArray?): List<List<JSONObject>> {
        if (runs == null || runs.length() == 0) return emptyList()
        val groups = mutableListOf<MutableList<JSONObject>>()
        var current = mutableListOf<JSONObject>()
        for (i in 0 until runs.length()) {
            val run = runs.optJSONObject(i) ?: continue
            val text = run.optString("text")
            if (text.trim() == "•" || text.trim() == "·") {
                if (current.isNotEmpty()) {
                    groups += current
                    current = mutableListOf()
                }
            } else {
                current += run
            }
        }
        if (current.isNotEmpty()) groups += current
        return groups
    }

    internal fun extractRunsText(textObj: JSONObject?): String? {
        if (textObj == null) return null
        textObj.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs = textObj.optJSONArray("runs") ?: return null
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    internal fun extractBestThumbnail(obj: JSONObject?): String? {
        if (obj == null) return null
        val thumbnails = obj.optJSONArray("thumbnails")
            ?: obj.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            ?: obj.optJSONObject("croppedSquareThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            ?: return null

        var bestUrl: String? = null
        var bestArea = -1
        for (i in 0 until thumbnails.length()) {
            val t = thumbnails.optJSONObject(i) ?: continue
            val rawUrl = t.optString("url").takeIf { it.isNotBlank() } ?: continue
            val w = t.optInt("width", 0)
            val h = t.optInt("height", 0)
            val area = w * h
            if (area >= bestArea) {
                bestArea = area
                bestUrl = normalizeThumbnailUrl(rawUrl)
            }
        }
        return bestUrl
    }

    internal fun normalizeThumbnailUrl(url: String): String? {
        val httpsUrl = when {
            url.startsWith("https://") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("http://") -> "https://${url.removePrefix("http://")}"
            else -> return null
        }
        // Upscale tiny googleusercontent square covers (e.g. w60-h60 -> w544-h544)
        return httpsUrl.replace(SMALL_LH3_SIZE_REGEX, "=w544-h544-")
    }

    internal fun parseDurationMs(text: String): Long {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0L
        val sep = when {
            ':' in trimmed -> ':'
            '.' in trimmed -> '.'
            else -> return 0L
        }
        val parts = trimmed.split(sep)
        if (parts.size !in 2..3) return 0L
        // For dot-formatted durations (e.g. Indonesian "3.45", "1.02.03"), require exact 2-digit
        // seconds (and 2-digit minutes for h.mm.ss) so decimals like "3.5" are never misread.
        if (sep == '.') {
            if (parts.last().length != 2) return 0L
            if (parts.size == 3 && parts[1].length != 2) return 0L
        }
        val values = parts.map { it.toLongOrNull() ?: return 0L }
        if (values.any { it < 0L }) return 0L
        if (values.last() >= 60L) return 0L
        if (values.size == 3 && values[1] >= 60L) return 0L

        var totalSec = 0L
        for (value in values) {
            totalSec = totalSec * 60L + value
        }
        return totalSec * 1000L
    }

    private fun defaultVideoThumb(videoId: String): String =
        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    private const val MUSIC_VIDEO_TYPE_ATV = "MUSIC_VIDEO_TYPE_ATV"
    private const val MUSIC_VIDEO_TYPE_OMV = "MUSIC_VIDEO_TYPE_OMV"
    private const val MUSIC_VIDEO_TYPE_UGC = "MUSIC_VIDEO_TYPE_UGC"
    private val YEAR_REGEX = Regex("""^\d{4}$""")
    private val SMALL_LH3_SIZE_REGEX = Regex("""=w\d{2,3}-h\d{2,3}-""")
    private val TYPE_LABELS = setOf(
        "song", "video", "artist", "album", "single", "ep", "playlist", "podcast", "episode",
        "lagu", "artis", "daftar putar",
    )
    private val TITLE_NOISE_WORDS = setOf(
        "official", "video", "music", "mv", "audio", "lyric", "lyrics", "hd", "4k", "remaster",
        "remastered", "ver", "version", "feat", "ft", "the",
    )
}
