package io.github.axtraplugins.ryzumi.ytmusic

import frb.axtra.network.NetKind
import frb.axtra.network.NetLink
import frb.axtra.network.NetResult
import frb.axtra.network.NetTrack
import frb.axtra.network.NetUnavailable
import io.github.axtraplugins.ryzumi.ytmusic.config.AudioQuality
import io.github.axtraplugins.ryzumi.ytmusic.config.StreamClientPreference
import io.github.axtraplugins.ryzumi.ytmusic.config.YtMusicConfig
import io.github.axtraplugins.ryzumi.ytmusic.innertube.InnerTubeClient
import io.github.axtraplugins.ryzumi.ytmusic.parser.YtMusicLinkParser
import io.github.axtraplugins.ryzumi.ytmusic.parser.YtMusicParsers
import io.github.axtraplugins.ryzumi.ytmusic.stream.YtMusicStreamResolver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtMusicParsersTest {

    private val testConfig = object : YtMusicConfig {
        override val audioQuality = AudioQuality.AUTO
        override val streamClient = StreamClientPreference.AUTO
        override val cookie: String? = null
        override val languageCode = "en"
        override val countryCode = "US"
    }

    @Test
    fun linkParserHandlesAllYoutubeFormats() {
        assertEquals(
            NetLink.Song("ytmusic:dQw4w9WgXcQ", "PL123"),
            YtMusicLinkParser.parse("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123"),
        )
        assertEquals(
            NetLink.Song("ytmusic:dQw4w9WgXcQ", null),
            YtMusicLinkParser.parse("Check this out: https://youtu.be/dQw4w9WgXcQ!"),
        )
        assertEquals(
            NetLink.Playlist("RDCLAK5uy_abc123"),
            YtMusicLinkParser.parse("https://music.youtube.com/playlist?list=RDCLAK5uy_abc123"),
        )
        assertEquals(
            NetLink.Album("MPREb_12345"),
            YtMusicLinkParser.parse("https://music.youtube.com/browse/MPREb_12345"),
        )
        assertEquals(
            NetLink.Album("OLAK5uy_abc123"),
            YtMusicLinkParser.parse("https://music.youtube.com/playlist?list=OLAK5uy_abc123"),
        )
        assertEquals(
            NetLink.Song("ytmusic:dQw4w9WgXcQ", null),
            YtMusicLinkParser.parse("music.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
        assertEquals(
            NetLink.Song("ytmusic:dQw4w9WgXcQ", null),
            YtMusicLinkParser.parse("youtu.be/dQw4w9WgXcQ"),
        )
        assertEquals(
            NetLink.Song("ytmusic:dQw4w9WgXcQ", null),
            YtMusicLinkParser.parse("ytmusic:dQw4w9WgXcQ"),
        )
        assertEquals(
            NetLink.Artist("UCuAXFkgsw1L7xaCfnd5JJOw"),
            YtMusicLinkParser.parse("https://music.youtube.com/channel/UCuAXFkgsw1L7xaCfnd5JJOw"),
        )
        assertNull(YtMusicLinkParser.parse("https://open.spotify.com/track/123"))
        assertNull(YtMusicLinkParser.parse("just a normal search query"))
    }

    @Test
    fun durationAndThumbnailHelpersWork() {
        assertEquals(213_000L, YtMusicParsers.parseDurationMs("3:33"))
        assertEquals(3_723_000L, YtMusicParsers.parseDurationMs("1:02:03"))
        assertEquals(225_000L, YtMusicParsers.parseDurationMs("3.45"))
        assertEquals(3_723_000L, YtMusicParsers.parseDurationMs("1.02.03"))
        assertEquals(0L, YtMusicParsers.parseDurationMs("3.5"))
        assertEquals(0L, YtMusicParsers.parseDurationMs("3.99"))
        assertEquals(0L, YtMusicParsers.parseDurationMs("not a time"))

        assertEquals(
            "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj",
            YtMusicParsers.normalizeThumbnailUrl("http://lh3.googleusercontent.com/abc=w60-h60-l90-rj"),
        )
    }

    @Test
    fun streamFormatRankingFiltersCipherAndPreviews() {
        val resolver = YtMusicStreamResolver(InnerTubeClient(testConfig), testConfig)
        val streamingData = JSONObject().put(
            "adaptiveFormats",
            JSONArray()
                // Ciphered (no url) -> skipped
                .put(JSONObject().put("itag", 251).put("mimeType", "audio/webm; codecs=\"opus\"").put("bitrate", 160000))
                // Video -> skipped
                .put(JSONObject().put("itag", 137).put("mimeType", "video/mp4").put("url", "https://example.com/v").put("bitrate", 2000000))
                // Short preview -> skipped
                .put(
                    JSONObject()
                        .put("itag", 140)
                        .put("mimeType", "audio/mp4; codecs=\"mp4a.40.2\"")
                        .put("url", "https://example.com/preview")
                        .put("bitrate", 128000)
                        .put("approxDurationMs", "30000"),
                )
                // Full M4A
                .put(
                    JSONObject()
                        .put("itag", 140)
                        .put("mimeType", "audio/mp4; codecs=\"mp4a.40.2\"")
                        .put("url", "https://example.com/m4a")
                        .put("bitrate", 128000)
                        .put("contentLength", "3500000")
                        .put("approxDurationMs", "210000"),
                )
                // Full Opus
                .put(
                    JSONObject()
                        .put("itag", 251)
                        .put("mimeType", "audio/webm; codecs=\"opus\"")
                        .put("url", "https://example.com/opus")
                        .put("bitrate", 155000)
                        .put("contentLength", "4100000")
                        .put("approxDurationMs", "210000"),
                ),
        )

        val high = resolver.extractAudioCandidates(streamingData, expectedDurationMs = 212_000L, quality = AudioQuality.AUTO)
        assertEquals(2, high.size)
        assertEquals("https://example.com/opus", high[0].url)
        assertEquals("audio/webm", high[0].mimeType)

        val low = resolver.extractAudioCandidates(streamingData, expectedDurationMs = 212_000L, quality = AudioQuality.LOW)
        assertEquals(2, low.size)
        assertEquals("https://example.com/m4a", low[0].url)
        assertEquals("audio/mp4", low[0].mimeType)
    }

    @Test
    fun parseSearchSongsExtractsTrack() {
        val searchJson = JSONObject(
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "dQw4w9WgXcQ" },
                                  "thumbnail": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": {
                                        "thumbnails": [
                                          { "url": "https://lh3.googleusercontent.com/x=w120-h120-l90-rj", "width": 120, "height": 120 }
                                        ]
                                      }
                                    }
                                  },
                                  "flexColumns": [
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Never Gonna Give You Up" }] } } },
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [
                                      { "text": "Rick Astley", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCuAXFkgsw1L7xaCfnd5JJOw" } } },
                                      { "text": " • " },
                                      { "text": "Whenever You Need Somebody", "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_xyz" } } },
                                      { "text": " • " },
                                      { "text": "3:33" }
                                    ] } } }
                                  ]
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        )

        val results = YtMusicParsers.parseSearch(searchJson, NetKind.SONGS)
        assertEquals(1, results.size)
        val song = (results[0] as NetResult.Song).track
        assertEquals("ytmusic:dQw4w9WgXcQ", song.uri)
        assertEquals("Never Gonna Give You Up", song.title)
        assertEquals("Rick Astley", song.artist)
        assertEquals("UCuAXFkgsw1L7xaCfnd5JJOw", song.artistId)
        assertEquals("Whenever You Need Somebody", song.album)
        assertEquals("MPREb_xyz", song.albumId)
        assertEquals(213_000L, song.durationMs)
        assertEquals("https://lh3.googleusercontent.com/x=w544-h544-l90-rj", song.thumbnail)
    }

    @Test
    fun sapisidHashGeneratedFromCookie() {
        val header = InnerTubeClient.buildSapisidAuthHeader(
            cookie = "PREF=f1=50000000; SAPISID=test_sapisid_value; SID=abc",
            origin = "https://music.youtube.com",
        )
        assertNotNull(header)
        assertTrue(header!!.startsWith("SAPISIDHASH "))

        val header1p = InnerTubeClient.buildSapisidAuthHeader(
            cookie = "__Secure-1PAPISID=test_1p_value; __Secure-1PSID=abc",
            origin = "https://music.youtube.com",
        )
        assertNotNull(header1p)
        assertTrue(header1p!!.startsWith("SAPISIDHASH "))
    }

    @Test
    fun parseNextSimilarPrefersAtvCounterpartOverMusicVideo() {
        val nextJson = JSONObject(
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "musicQueueRenderer": {
                              "content": {
                                "playlistPanelRenderer": {
                                  "contents": [
                                    {
                                      "playlistPanelVideoWrapperRenderer": {
                                        "primaryRenderer": {
                                          "playlistPanelVideoRenderer": {
                                            "videoId": "omvVideoId01",
                                            "title": { "runs": [{ "text": "Song MV" }] },
                                            "longBylineText": { "runs": [{ "text": "Artist A" }] },
                                            "lengthText": { "runs": [{ "text": "4:20" }] },
                                            "navigationEndpoint": {
                                              "watchEndpoint": {
                                                "videoId": "omvVideoId01",
                                                "watchEndpointMusicSupportedConfigs": {
                                                  "watchEndpointMusicConfig": {
                                                    "musicVideoType": "MUSIC_VIDEO_TYPE_OMV"
                                                  }
                                                }
                                              }
                                            }
                                          }
                                        },
                                        "counterpart": [{
                                          "counterpartRenderer": {
                                            "playlistPanelVideoRenderer": {
                                              "videoId": "atvAudioId01",
                                              "title": { "runs": [{ "text": "Song Studio" }] },
                                              "longBylineText": { "runs": [{ "text": "Artist A" }] },
                                              "lengthText": { "runs": [{ "text": "3:45" }] },
                                              "navigationEndpoint": {
                                                "watchEndpoint": {
                                                  "videoId": "atvAudioId01",
                                                  "watchEndpointMusicSupportedConfigs": {
                                                    "watchEndpointMusicConfig": {
                                                      "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                                    }
                                                  }
                                                }
                                              }
                                            }
                                          }
                                        }]
                                      }
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )

        val tracks = YtMusicParsers.parseNextSimilar(nextJson, seedVideoId = "seed123")
        assertEquals(1, tracks.size)
        assertEquals("ytmusic:atvAudioId01", tracks[0].uri)
        assertEquals("Song Studio", tracks[0].title)
        assertEquals(225_000L, tracks[0].durationMs)
    }

    @Test
    fun parseHomeFeedAndLyricsAndLoudnessWork() {
        val homeJson = JSONObject(
            """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "contents": [{
                                "musicTwoRowItemRenderer": {
                                  "title": { "runs": [{ "text": "Dear God" }] },
                                  "subtitle": { "runs": [{ "text": "Avenged Sevenfold", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC123" } } }] },
                                  "navigationEndpoint": { "watchEndpoint": { "videoId": "mzX0rhF8buo" } }
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        )
        val feed = YtMusicParsers.parseHomeFeed(homeJson)
        assertEquals(1, feed.size)
        assertEquals("ytmusic:mzX0rhF8buo", feed[0].uri)
        assertEquals("Dear God", feed[0].title)
        assertEquals("Avenged Sevenfold", feed[0].artist)
        assertEquals("UC123", feed[0].artistId)

        val nextWithLyrics = JSONObject(
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [
                        { "tabRenderer": { "title": "Up next" } },
                        { "tabRenderer": { "title": "Lyrics", "endpoint": { "browseEndpoint": { "browseId": "MPLYt_abc123" } } } }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals("MPLYt_abc123", YtMusicParsers.parseLyricsBrowseId(nextWithLyrics))

        val lyricsBrowse = JSONObject(
            """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicDescriptionShelfRenderer": {
                              "description": { "runs": [{ "text": "Line 1\nLine 2" }] },
                              "footer": { "runs": [{ "text": "Source: Musixmatch" }] }
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        )
        val lyrics = YtMusicParsers.parseLyrics(lyricsBrowse)
        assertNotNull(lyrics)
        assertEquals("Line 1\nLine 2", lyrics!!.text)
        assertEquals("Source: Musixmatch", lyrics.credit)

        val playerJson = JSONObject().put(
            "playerConfig",
            JSONObject().put("audioConfig", JSONObject().put("loudnessDb", 3.5)),
        )
        assertEquals(-10.5f, YtMusicStreamResolver.extractLoudnessLufs(playerJson))
    }

    @Test
    fun parseTimedLyricsFormatsLrc() {
        val timedBrowse = JSONObject(
            """
            {
              "contents": {
                "elementRenderer": {
                  "newElement": {
                    "type": {
                      "componentType": {
                        "model": {
                          "timedLyricsModel": {
                            "lyricsData": {
                              "sourceMessage": "Source: LyricFind",
                              "timedLyricsData": [
                                { "lyricLine": "First line", "cueRange": { "startTimeMilliseconds": "12340" } },
                                { "lyricLine": "Second line", "cueRange": { "startTimeMilliseconds": "65500" } }
                              ]
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )
        val lyrics = YtMusicParsers.parseLyrics(timedBrowse)
        assertNotNull(lyrics)
        assertEquals("[00:12.34]First line\n[01:05.50]Second line", lyrics!!.text)
        assertEquals("Source: LyricFind", lyrics.credit)
    }

    @Test
    fun parseAlbumPagePopulatesYearTrackNumbersAndAlbumId() {
        val albumJson = JSONObject(
            """
            {
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Senyawa" }] },
                  "straplineTextOne": { "runs": [{ "text": "Chrisye" }] },
                  "subtitle": { "runs": [{ "text": "Album" }, { "text": " • " }, { "text": "2004" }] }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "vidTrack001" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Menunggumu" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "3:45" }] } } }
                                    ]
                                  }
                                },
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "vidTrack002" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Track Two" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "4:00" }] } } }
                                    ]
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        )
        val album = YtMusicParsers.parseAlbumPage(albumJson, "MPREb_senyawa")
        assertEquals(2, album.tracks.size)
        assertEquals(1, album.tracks[0].trackNumber)
        assertEquals(2, album.tracks[1].trackNumber)
        assertEquals(2004, album.tracks[0].year)
        assertEquals("MPREb_senyawa", album.tracks[0].albumId)
    }

    @Test
    fun parseOfficialMusicVideoAndVideoFormatSelectionWork() {
        val nextJson = JSONObject(
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "musicQueueRenderer": {
                              "content": {
                                "playlistPanelRenderer": {
                                  "contents": [
                                    {
                                      "playlistPanelVideoWrapperRenderer": {
                                        "primaryRenderer": {
                                          "playlistPanelVideoRenderer": {
                                            "videoId": "atvSongId01",
                                            "title": { "runs": [{ "text": "Song Audio" }] },
                                            "lengthText": { "runs": [{ "text": "3:33" }] },
                                            "navigationEndpoint": {
                                              "watchEndpoint": {
                                                "videoId": "atvSongId01",
                                                "watchEndpointMusicSupportedConfigs": {
                                                  "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                                }
                                              }
                                            }
                                          }
                                        },
                                        "counterpart": [{
                                          "counterpartRenderer": {
                                            "playlistPanelVideoRenderer": {
                                              "videoId": "omvVideoId1",
                                              "title": { "runs": [{ "text": "Song Official MV" }] },
                                              "lengthText": { "runs": [{ "text": "3:45" }] },
                                              "navigationEndpoint": {
                                                "watchEndpoint": {
                                                  "videoId": "omvVideoId1",
                                                  "watchEndpointMusicSupportedConfigs": {
                                                    "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" }
                                                  }
                                                }
                                              }
                                            }
                                          }
                                        }]
                                      }
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )
        val omv = YtMusicParsers.parseOfficialMusicVideo(nextJson, "atvSongId01")
        assertNotNull(omv)
        assertEquals("omvVideoId1", omv!!.videoId)
        assertEquals("Song Official MV", omv.title)
        assertEquals(225_000L, omv.durationMs)
        assertNull(YtMusicParsers.parseOfficialMusicVideo(nextJson, "unknownId99"))

        val resolver = YtMusicStreamResolver(InnerTubeClient(testConfig), testConfig)
        val streamingData = JSONObject().put(
            "adaptiveFormats",
            JSONArray()
                .put(JSONObject().put("itag", 137).put("mimeType", "video/mp4; codecs=\"avc1.640028\"").put("url", "https://example.com/1080p").put("height", 1080).put("bitrate", 3000000))
                .put(JSONObject().put("itag", 247).put("mimeType", "video/webm; codecs=\"vp9\"").put("url", "https://example.com/720p-vp9").put("height", 720).put("bitrate", 1500000))
                .put(JSONObject().put("itag", 136).put("mimeType", "video/mp4; codecs=\"avc1.4d401f\"").put("url", "https://example.com/720p-h264").put("height", 720).put("bitrate", 1400000))
                .put(JSONObject().put("itag", 140).put("mimeType", "audio/mp4").put("url", "https://example.com/audio").put("bitrate", 128000)),
        )
        val candidates = resolver.extractVideoCandidates(streamingData, maxHeight = 720)
        assertEquals(2, candidates.size)
        assertEquals("https://example.com/720p-h264", candidates[0].url)
        assertEquals(720, candidates[0].height)

        // Fallback OMV search: accepts artist's own OMV, ignores UGC or other artist
        val videoSearchJson = JSONObject(
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "fanCover001" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song Cover" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Other Channel" }] } } }
                                    ],
                                    "overlay": { "musicItemThumbnailOverlayRenderer": { "content": { "musicPlayButtonRenderer": { "playNavigationEndpoint": { "watchEndpoint": { "videoId": "fanCover001", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_UGC" } } } } } } } }
                                  }
                                },
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "artistOmv01" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song Official MV" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "RADWIMPS", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCradwimps" } } }, { "text": " • " }, { "text": "4:10" }] } } }
                                    ],
                                    "overlay": { "musicItemThumbnailOverlayRenderer": { "content": { "musicPlayButtonRenderer": { "playNavigationEndpoint": { "watchEndpoint": { "videoId": "artistOmv01", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } } } } } }
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        )
        val matched = YtMusicParsers.parseOfficialMusicVideoFromSearch(videoSearchJson, "Song", "RADWIMPS", "UCradwimps")
        assertNotNull(matched)
        assertEquals("artistOmv01", matched!!.videoId)
        assertEquals(250_000L, matched.durationMs)
        // Must reject different song by same artist (e.g. Nod-Krai must NOT match Cure For Me)
        assertNull(YtMusicParsers.parseOfficialMusicVideoFromSearch(videoSearchJson, "Nod-Krai", "RADWIMPS", "UCradwimps"))
        assertNull(YtMusicParsers.parseOfficialMusicVideoFromSearch(videoSearchJson, "Song", "Someone Else", "UCother"))
    }

    @Test
    fun parseArtistPageExtractsDescriptionAndRelatedArtists() {
        val artistJson = JSONObject(
            """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "YOASOBI" }] },
                  "description": { "runs": [{ "text": "Japanese music duo composed of Ayase and ikura." }] }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "YOASOBI" }] },
                                    "subtitle": { "runs": [{ "text": "Self" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UCyoasobi",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                        }
                                      }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Yorushika" }] },
                                    "subtitle": { "runs": [{ "text": "5.2M monthly audience" }] },
                                    "thumbnailRenderer": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": {
                                          "thumbnails": [{ "url": "https://lh3.googleusercontent.com/yorushika=w120-h120-l90-rj", "width": 120, "height": 120 }]
                                        }
                                      }
                                    },
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UCyorushika",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                        }
                                      }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "THE BOOK" }] },
                                    "subtitle": { "runs": [{ "text": "2021" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "MPREb_book",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" }
                                        }
                                      }
                                    }
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        )

        val artist = YtMusicParsers.parseArtistPage(artistJson, "UCyoasobi")
        assertEquals("YOASOBI", artist.name)
        assertEquals("Japanese music duo composed of Ayase and ikura.", artist.description)
        assertEquals(1, artist.albums.size)
        assertEquals("MPREb_book", artist.albums[0].id)
        assertEquals(1, artist.related.size)
        assertEquals("UCyorushika", artist.related[0].id)
        assertEquals("Yorushika", artist.related[0].name)
        assertEquals("5.2M monthly audience", artist.related[0].caption)
        assertEquals("https://lh3.googleusercontent.com/yorushika=w544-h544-l90-rj", artist.related[0].thumbnail)
    }

    @Test
    fun playabilityFailureMapsToNetUnavailableReason() {
        assertEquals(
            NetUnavailable.Reason.REGION,
            YtMusicStreamResolver.classifyPlayabilityFailure(
                "UNPLAYABLE",
                "The uploader has not made this video available in your country",
            ),
        )
        assertEquals(
            NetUnavailable.Reason.PLAN,
            YtMusicStreamResolver.classifyPlayabilityFailure(
                "UNPLAYABLE",
                "This video is available to Music Premium members only",
            ),
        )
        assertEquals(
            NetUnavailable.Reason.REMOVED,
            YtMusicStreamResolver.classifyPlayabilityFailure(
                "ERROR",
                "This video is unavailable",
            ),
        )
        assertEquals(
            NetUnavailable.Reason.SIGN_IN,
            YtMusicStreamResolver.classifyPlayabilityFailure(
                "LOGIN_REQUIRED",
                "Sign in to confirm your age",
            ),
        )
        assertEquals(
            NetUnavailable.Reason.BUSY,
            YtMusicStreamResolver.classifyPlayabilityFailure(
                "ERROR",
                "Too many requests, please try again later",
            ),
        )

        val best = YtMusicStreamResolver.selectBestUnavailable(
            listOf(
                NetUnavailable.Reason.SIGN_IN to "Sign in",
                NetUnavailable.Reason.REGION to "Not available in your country",
            ),
        )
        assertEquals(NetUnavailable.Reason.REGION, best?.first)
    }

    @Test
    fun findRankingPrefersExactTitleArtistAndDuration() {
        val target = NetTrack(
            uri = "other:track1",
            title = "Idol",
            artist = "YOASOBI",
            durationMs = 213_000L,
            thumbnail = null,
            album = "THE BOOK 3",
            isrc = "JPU902301234",
        )
        val slowRemix = NetTrack(
            uri = "ytmusic:remix001",
            title = "Idol (Slowed + Reverb)",
            artist = "Nightcore Channel",
            durationMs = 260_000L,
            thumbnail = null,
        )
        val exactMatch = NetTrack(
            uri = "ytmusic:exact001",
            title = "Idol",
            artist = "YOASOBI",
            durationMs = 214_000L,
            thumbnail = null,
            album = "THE BOOK 3",
        )
        val ranked = YtMusicNetworkSource.rankFindCandidates(target, listOf(slowRemix, exactMatch))
        assertEquals("ytmusic:exact001", ranked.first().uri)
    }
}
