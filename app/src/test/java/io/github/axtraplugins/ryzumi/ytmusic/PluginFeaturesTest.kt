package io.github.axtraplugins.ryzumi.ytmusic

import io.github.axtraplugins.ryzumi.ytmusic.innertube.InnerTubeClient
import io.github.axtraplugins.ryzumi.ytmusic.parser.YtMusicParsers
import io.github.axtraplugins.ryzumi.ytmusic.update.PluginUpdateChecker
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginFeaturesTest {

    @Test
    fun parseAccountMenuExtractsProfileAndPhoto() {
        val json = JSONObject(
            """
            {
              "actions": [
                {
                  "openPopupAction": {
                    "popup": {
                      "multiPageMenuRenderer": {
                        "header": {
                          "activeAccountHeaderRenderer": {
                            "accountName": { "runs": [{ "text": "Fatih Firdaus" }] },
                            "channelHandle": { "runs": [{ "text": "@fatihfirdaus" }] },
                            "accountPhoto": {
                              "thumbnails": [
                                { "url": "https://lh3.googleusercontent.com/a/avatar=s88-c-k-c0x00ffffff-no-rj", "width": 88, "height": 88 },
                                { "url": "https://lh3.googleusercontent.com/a/avatar=s176-c-k-c0x00ffffff-no-rj", "width": 176, "height": 176 }
                              ]
                            }
                          }
                        }
                      }
                    }
                  }
                }
              ]
            }
            """.trimIndent(),
        )

        val info = YtMusicParsers.parseAccountMenu(json)
        assertNotNull(info)
        assertEquals("Fatih Firdaus", info?.name)
        assertEquals("@fatihfirdaus", info?.handle)
        assertEquals("https://lh3.googleusercontent.com/a/avatar=s176-c-k-c0x00ffffff-no-rj", info?.avatarUrl)
    }

    @Test
    fun parseAccountMenuReturnsNullWhenUnauthenticated() {
        assertNull(YtMusicParsers.parseAccountMenu(JSONObject("{}")))
        assertNull(YtMusicParsers.parseAccountMenu(JSONObject("""{"actions": []}""")))
    }

    @Test
    fun parseLibraryItemsExtractsPlaylistsAndAlbumsCleanly() {
        val playlistsJson = JSONObject(
            """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "gridRenderer": {
                              "items": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Liked Music" }] },
                                    "subtitle": { "runs": [{ "text": "Auto playlist" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLLM" } }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "AI music" }] },
                                    "subtitle": { "runs": [{ "text": "Fatih Firdaus • 6 tracks" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL_AI_123" } }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Episodes for Later" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLSE" } }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Gabut" }] },
                                    "subtitle": { "runs": [{ "text": "10 tracks" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "PL_GABUT_456" } }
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

        val playlists = YtMusicParsers.parseLibraryItems(playlistsJson, isAlbum = false)
        assertEquals(2, playlists.size)
        assertEquals("PL_AI_123", playlists[0].id)
        assertEquals("AI music", playlists[0].title)
        assertEquals("PL_GABUT_456", playlists[1].id)
        assertEquals("Gabut", playlists[1].title)

        val albumsJson = JSONObject(
            """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "gridRenderer": {
                              "items": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Random Access Memories" }] },
                                    "subtitle": { "runs": [{ "text": "Daft Punk" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_12345" } }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Not an album" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL_OTHER" } }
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

        val albums = YtMusicParsers.parseLibraryItems(albumsJson, isAlbum = true)
        assertEquals(1, albums.size)
        assertEquals("MPREb_12345", albums[0].id)
        assertEquals("Random Access Memories", albums[0].title)
        assertTrue(albums[0].isAlbum)
    }

    @Test
    fun updateCheckerComparesSemverAndParsesRelease() {
        assertTrue(PluginUpdateChecker.isNewerVersion("1.5.0", "v1.6.0"))
        assertTrue(PluginUpdateChecker.isNewerVersion("1.6.0", "1.6.1"))
        assertTrue(PluginUpdateChecker.isNewerVersion("1.6.0", "2.0.0"))
        assertTrue(PluginUpdateChecker.isNewerVersion("1.6.0-beta.1", "v1.6.0"))
        assertFalse(PluginUpdateChecker.isNewerVersion("1.6.0", "v1.6.0"))
        assertFalse(PluginUpdateChecker.isNewerVersion("1.6.0", "1.5.9"))
        assertFalse(PluginUpdateChecker.isNewerVersion("1.6.0", "1.6.0-rc.1"))

        val releaseJson = JSONObject(
            """
            {
              "tag_name": "v1.7.0",
              "html_url": "https://github.com/ShirokamiRyzen/Axtra-YT_Music/releases/tag/v1.7.0",
              "draft": false,
              "body": "New features and fixes",
              "assets": [
                {
                  "name": "axtra-ytmusic-v1.7.0-universal.apk.sha256",
                  "browser_download_url": "https://example.com/sha256"
                },
                {
                  "name": "axtra-ytmusic-v1.7.0-universal.apk",
                  "browser_download_url": "https://example.com/app.apk"
                }
              ]
            }
            """.trimIndent(),
        )

        val release = PluginUpdateChecker.parseLatestRelease(releaseJson)
        assertNotNull(release)
        assertEquals("v1.7.0", release?.tagName)
        assertEquals("1.7.0", release?.versionName)
        assertEquals("https://example.com/app.apk", release?.apkDownloadUrl)
        assertEquals("New features and fixes", release?.notes)

        val draftJson = JSONObject("""{"tag_name": "v1.8.0", "draft": true}""")
        assertNull(PluginUpdateChecker.parseLatestRelease(draftJson))
    }

    @Test
    fun sanitizeCookieHeaderStripsControlCharsAndPrefixes() {
        val raw = "Cookie: __Secure-3PAPISID=abc\u0001def; \r\n__Secure-3PSID=xyz\u0000\u007F123\nPREF=f6=40000000&tz=Asia.Jakarta\u0085"
        val cleaned = InnerTubeClient.sanitizeCookieHeader(raw)
        assertEquals(
            "__Secure-3PAPISID=abcdef; __Secure-3PSID=xyz123; PREF=f6=40000000&tz=Asia.Jakarta",
            cleaned,
        )
    }

    @Test
    fun formatReleaseNotesStripsMarkdownAndRequirements() {
        val raw = """
            ## YT Music for Axtra v1.7.1

            ### Changes
            - fix: use native WebView UA for Google login (v1.7.1) (4969e91)

            ### Requirements
            - **Axtra MP** (versionCode 10+)
            - **Android 9.0+** (API 28+)
            **Full Changelog**: https://github.com/ShirokamiRyzen/Axtra-YT_Music/compare/v1.7.0...v1.7.1
        """.trimIndent()

        val formatted = PluginUpdateChecker.formatReleaseNotes(raw, maxLines = 6)
        assertEquals(
            "What's new:\n• fix: use native WebView UA for Google login (v1.7.1)",
            formatted,
        )
    }
}
