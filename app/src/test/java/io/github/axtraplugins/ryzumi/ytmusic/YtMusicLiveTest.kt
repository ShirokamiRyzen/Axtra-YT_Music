package io.github.axtraplugins.ryzumi.ytmusic

import frb.axtra.network.NetKind
import frb.axtra.network.NetResult
import io.github.axtraplugins.ryzumi.ytmusic.config.AudioQuality
import io.github.axtraplugins.ryzumi.ytmusic.config.StreamClientPreference
import io.github.axtraplugins.ryzumi.ytmusic.config.YtMusicConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in live integration test against YouTube Music.
 * Run with: `./gradlew :app:testDebugUnitTest -DrunLiveTests=true --rerun-tasks`
 */
class YtMusicLiveTest {

    private val config = object : YtMusicConfig {
        override val audioQuality = AudioQuality.AUTO
        override val streamClient = StreamClientPreference.AUTO
        override val cookie: String? = null
        override val languageCode = "en"
        override val countryCode = "US"
    }

    @Test
    fun liveSearchStreamAlbumArtistSimilar() = runBlocking {
        assumeTrue("Live tests disabled; pass -DrunLiveTests=true", java.lang.Boolean.getBoolean("runLiveTests"))

        val source = YtMusicNetworkSource(config)

        // 1. Search songs
        val songResults = source.search("Rick Astley Never Gonna Give You Up", NetKind.SONGS)
        assertTrue("Expected song search hits", songResults.isNotEmpty())
        val firstSong = (songResults.first() as NetResult.Song).track
        println("LIVE SONG: ${firstSong.uri} | ${firstSong.title} - ${firstSong.artist} (${firstSong.durationMs}ms)")
        assertTrue(firstSong.uri.startsWith("ytmusic:"))

        // 2. Resolve direct plain-HTTP audio stream
        val stream = source.stream(firstSong.uri)
        println("LIVE STREAM: ${stream.mimeType} @ ${stream.bitrate}bps len=${stream.contentLength} exp=${stream.expiresInSec}s")
        assertTrue(stream.uri.startsWith("https://"))
        assertTrue(stream.mimeType.startsWith("audio/"))
        assertTrue(stream.expiresInSec > 0)

        // 3. Song details
        val details = source.song(firstSong.uri)
        println("LIVE DETAILS: ${details.title} by ${details.artist}")
        assertTrue(details.title.isNotBlank())

        // 4. Similar / radio tracks
        val similar = source.similar(firstSong.uri)
        println("LIVE SIMILAR: ${similar.size} tracks")
        assertTrue("Expected similar tracks", similar.isNotEmpty())
        assertFalse("Seed track must be excluded from similar()", similar.any { it.uri == firstSong.uri })

        // 4b. Lyrics (check timed LRC vs plain text & latency)
        val tLyrics = System.currentTimeMillis()
        val lyrics = source.lyrics(firstSong.uri)
        val lyricsMs = System.currentTimeMillis() - tLyrics
        println("LIVE LYRICS (${lyricsMs}ms): credit=${lyrics?.credit} | timed=${lyrics?.text?.contains(Regex("""\[\d{2}:\d{2}\.\d{2}\]"""))} | preview=${lyrics?.text?.lines()?.take(4)?.joinToString(" / ")}")
        assertNotNull("Expected lyrics for Rick Astley", lyrics)

        // 4c. Home feed
        val tFeed = System.currentTimeMillis()
        val feed = source.feed()
        val feedMs = System.currentTimeMillis() - tFeed
        println("LIVE FEED (${feedMs}ms): ${feed.size} tracks | first=${feed.firstOrNull()?.title}")

        // 4d. Official Music Video (OMV)
        val tVideo = System.currentTimeMillis()
        val video = source.video(firstSong.uri, 720)
        val videoMs = System.currentTimeMillis() - tVideo
        println("LIVE VIDEO (${videoMs}ms): title=${video?.title} | height=${video?.height} | format=${video?.stream?.format} | mime=${video?.stream?.mimeType}")

        // 4e. Verify stream() still works for a second song AFTER lyrics() (ANDROID_MUSIC) and video() ran
        val secondSong = similar.first()
        val secondStream = source.stream(secondSong.uri)
        println("LIVE STREAM #2 AFTER LYRICS/VIDEO: ${secondSong.title} -> ${secondStream.mimeType} @ ${secondStream.bitrate}bps")
        assertTrue(secondStream.uri.startsWith("https://"))

        // 5. Search & load album
        val albumResults = source.search("Random Access Memories Daft Punk", NetKind.ALBUMS)
        val firstAlbum = albumResults.filterIsInstance<NetResult.Album>().firstOrNull()
        assertNotNull("Expected album search hit", firstAlbum)
        val albumList = source.album(firstAlbum!!.id)
        println("LIVE ALBUM: ${albumList.title} (${albumList.tracks.size} tracks, firstDur=${albumList.tracks.firstOrNull()?.durationMs}ms)")
        assertTrue("Expected album tracks", albumList.tracks.isNotEmpty())

        // 6. Search & load artist
        val artistResults = source.search("RADWIMPS", NetKind.ARTISTS)
        val firstArtist = artistResults.filterIsInstance<NetResult.Artist>().firstOrNull()
        assertNotNull("Expected artist search hit", firstArtist)
        val artistPage = source.artist(firstArtist!!.id)
        println("LIVE ARTIST: ${artistPage.name} (songs=${artistPage.songs.size}, firstDur=${artistPage.songs.firstOrNull()?.durationMs}ms, albums=${artistPage.albums.size}, allSongs=${artistPage.allSongs})")
        assertTrue(artistPage.name.isNotBlank())

        // 7. Search & load playlist
        val playlistResults = source.search("lofi hip hop", NetKind.PLAYLISTS)
        val firstPlaylist = playlistResults.filterIsInstance<NetResult.Playlist>().firstOrNull()
        assertNotNull("Expected playlist search hit", firstPlaylist)
        val playlistList = source.playlist(firstPlaylist!!.id)
        println("LIVE PLAYLIST: ${playlistList.title} (${playlistList.tracks.size} tracks, firstDur=${playlistList.tracks.firstOrNull()?.durationMs}ms)")
        assertTrue("Expected playlist tracks", playlistList.tracks.isNotEmpty())

        // 8. Indonesian locale check (hl=id, gl=ID)
        val idConfig = object : YtMusicConfig {
            override val audioQuality = AudioQuality.AUTO
            override val streamClient = StreamClientPreference.AUTO
            override val cookie: String? = null
            override val languageCode = "id"
            override val countryCode = "ID"
        }
        val idSource = YtMusicNetworkSource(idConfig)
        val idSearch = idSource.search("RADWIMPS Sparkle", NetKind.SONGS)
        val idFirst = idSearch.filterIsInstance<NetResult.Song>().firstOrNull()?.track
        val idAlbum = idSource.album(firstAlbum.id)
        val idPlaylist = idSource.playlist(firstPlaylist.id)
        println("LIVE ID LOCALE: searchDur=${idFirst?.durationMs}ms | albumDur=${idAlbum.tracks.firstOrNull()?.durationMs}ms | playlistDur=${idPlaylist.tracks.firstOrNull()?.durationMs}ms")
        assertTrue("Expected ID locale search duration > 0", (idFirst?.durationMs ?: 0L) > 0L)
        assertTrue("Expected ID locale album duration > 0", (idAlbum.tracks.firstOrNull()?.durationMs ?: 0L) > 0L)
        assertTrue("Expected ID locale playlist duration > 0", (idPlaylist.tracks.firstOrNull()?.durationMs ?: 0L) > 0L)

        // 9. Verify lyrics() still returns timed LRC even when a web cookie is configured
        val cookieConfig = object : YtMusicConfig {
            override val audioQuality = AudioQuality.AUTO
            override val streamClient = StreamClientPreference.AUTO
            override val cookie: String = "__Secure-3PSID=fake_sid; SAPISID=fake_sapisid"
            override val languageCode = "id"
            override val countryCode = "ID"
        }
        val cookieLyrics = YtMusicNetworkSource(cookieConfig).lyrics("ytmusic:lYBUbBu4W08")
        println("LIVE LYRICS WITH COOKIE: credit=${cookieLyrics?.credit} | timed=${cookieLyrics?.text?.contains(Regex("""\[\d{2}:\d{2}\.\d{2}\]"""))}")
        assertNotNull("Expected lyrics even when web cookie is set", cookieLyrics)
    }
}
