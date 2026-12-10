package com.cadence.music.network.ytm

import com.cadence.music.data.model.BrowseItem
import com.cadence.music.network.lyrics.LyricsRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmParsersTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesHomeCarouselWithBasicHeaderRenderer() {
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [{ "text": "Listen again" }] }
                                }
                              },
                              "contents": [{
                                "musicTwoRowItemRenderer": {
                                  "title": { "runs": [{ "text": "The Slow Rush" }] },
                                  "subtitle": { "runs": [{ "text": "Album • Tame Impala" }] },
                                  "navigationEndpoint": {
                                    "browseEndpoint": { "browseId": "MPREb_123" }
                                  }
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
        """.trimIndent()

        val feed = YtmParsers.parseHomeFeed(json.parseToJsonElement(raw).jsonObject)
        assertEquals(1, feed.sections.size)
        assertEquals("Listen again", feed.sections[0].title)
        assertEquals(1, feed.sections[0].items.size)
        assertTrue(feed.sections[0].items[0] is BrowseItem.AlbumItem)
    }

    @Test
    fun parsesSearchResultsWrappedInItemSectionRendererAndSkipsVideoLabelAsArtist() {
        val raw = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "selected": true,
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "itemSectionRenderer": {
                              "contents": [{
                                "musicShelfRenderer": {
                                  "title": { "runs": [{ "text": "Songs" }] },
                                  "contents": [{
                                    "musicResponsiveListItemRenderer": {
                                      "flexColumns": [
                                        {
                                          "musicResponsiveListItemFlexColumnRenderer": {
                                            "text": {
                                              "runs": [{
                                                "text": "Oblivion",
                                                "navigationEndpoint": { "watchEndpoint": { "videoId": "abc123" } }
                                              }]
                                            }
                                          }
                                        },
                                        {
                                          "musicResponsiveListItemFlexColumnRenderer": {
                                            "text": {
                                              "runs": [
                                                { "text": "Video" },
                                                { "text": " • " },
                                                { "text": "Grimes" }
                                              ]
                                            }
                                          }
                                        }
                                      ]
                                    }
                                  }]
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
        """.trimIndent()

        val results = YtmParsers.parseSearchResults(json.parseToJsonElement(raw).jsonObject)
        assertEquals(1, results.sections.size)
        assertEquals("Songs", results.sections[0].title)
        val song = results.sections[0].items[0] as BrowseItem.SongItem
        assertNotEquals("Video", song.track.artistDisplay)
        assertEquals("Grimes", song.track.artistDisplay)
    }

    @Test
    fun cleansNoiseSuffixesFromTrackTitlesForLyricsLookup() {
        assertEquals("Oblivion", LyricsRepository.cleanTrackTitle("Oblivion (Official Audio)"))
        assertEquals("LEVA LEVA", LyricsRepository.cleanTrackTitle("LEVA LEVA (Slowed)"))
        assertEquals("Blinding Lights", LyricsRepository.cleanTrackTitle("Blinding Lights [Official Music Video]"))
    }
}
