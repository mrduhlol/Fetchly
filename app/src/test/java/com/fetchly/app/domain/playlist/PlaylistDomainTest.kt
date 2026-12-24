package com.fetchly.app.domain.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistDomainTest {

    // --------------------------------------------------------- PlaylistUrlDetector

    @Test
    fun detectsYouTubePlaylistsAndChannels() {
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.youtube.com/playlist?list=PL12345"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.youtube.com/watch?v=abc123&list=PL999"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://youtu.be/abc123?list=PL999"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.youtube.com/@mkbhd/videos"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://youtube.com/channel/UC1234567890"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.youtube.com/c/SomeChannel"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.youtube.com/user/OldChannel"))
    }

    @Test
    fun detectsOtherPlatformPlaylists() {
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://soundcloud.com/artist/sets/my-mix"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://artist.bandcamp.com/album/debut"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://vimeo.com/showcase/12345"))
        assertTrue(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.twitch.tv/collections/abc123"))
    }

    @Test
    fun rejectsSingleVideosAndInvalidUrls() {
        assertFalse(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertFalse(PlaylistUrlDetector.isPlaylistOrChannelUrl("https://soundcloud.com/artist/single-track"))
        assertFalse(PlaylistUrlDetector.isPlaylistOrChannelUrl("not a url"))
        assertFalse(PlaylistUrlDetector.isPlaylistOrChannelUrl(""))
        assertFalse(PlaylistUrlDetector.isPlaylistOrChannelUrl("ftp://youtube.com/playlist?list=PL123"))
    }

    @Test
    fun extractsPlaylistIdFromQuery() {
        assertEquals(
            "PLabc123",
            PlaylistUrlDetector.extractPlaylistId("https://www.youtube.com/watch?v=xyz&list=PLabc123&index=2"),
        )
        assertNull(PlaylistUrlDetector.extractPlaylistId("https://www.youtube.com/watch?v=xyz"))
    }

    // --------------------------------------------------------- PlaylistParser

    @Test
    fun parsesValidPlaylistJson() {
        val json = """
            {
              "ok": true,
              "title": "Roadtrip Mix",
              "uploader": "DJ Fetchly",
              "url": "https://www.youtube.com/playlist?list=PL123",
              "entryCount": 2,
              "truncated": true,
              "entries": [
                {
                  "id": "v1",
                  "title": "Track One",
                  "url": "https://www.youtube.com/watch?v=v1",
                  "durationSeconds": 185,
                  "uploader": "Artist A",
                  "thumbnailUrl": "https://img.example.com/1.jpg"
                },
                {
                  "id": "v2",
                  "title": "Track Two",
                  "url": "https://www.youtube.com/watch?v=v2",
                  "durationSeconds": 3661,
                  "uploader": "Artist B",
                  "thumbnailUrl": ""
                }
              ]
            }
        """.trimIndent()

        val result = PlaylistParser.parse(json)
        assertTrue(result is PlaylistParser.ParseResult.Success)
        val summary = (result as PlaylistParser.ParseResult.Success).summary
        assertEquals("Roadtrip Mix", summary.title)
        assertEquals("DJ Fetchly", summary.uploader)
        assertTrue(summary.truncated)
        assertEquals(2, summary.entryCount)
        assertEquals(3846, summary.totalDurationSeconds)
        assertEquals("3:05", summary.entries[0].formattedDuration)
        assertEquals("1:01:01", summary.entries[1].formattedDuration)
    }

    @Test
    fun handlesErrorAndMalformedJson() {
        val errorResult = PlaylistParser.parse("""{"ok":false,"error":"Private playlist"}""")
        assertTrue(errorResult is PlaylistParser.ParseResult.Error)
        assertEquals("Private playlist", (errorResult as PlaylistParser.ParseResult.Error).message)

        val malformed = PlaylistParser.parse("{not-json")
        assertTrue(malformed is PlaylistParser.ParseResult.Error)

        val emptyEntries = PlaylistParser.parse("""{"ok":true,"title":"Empty","entries":[]}""")
        assertTrue(emptyEntries is PlaylistParser.ParseResult.Error)
    }

    // --------------------------------------------------------- PlaylistSelectionState

    @Test
    fun selectionOperationsWorkCorrectly() {
        val entries = listOf(
            PlaylistEntry("a", "A", "https://example.com/a", 60, "U", ""),
            PlaylistEntry("b", "B", "https://example.com/b", 120, "U", ""),
            PlaylistEntry("c", "C", "https://example.com/c", 0, "U", ""),
        )
        val summary = PlaylistSummary("Test", "U", "https://example.com/list", entries)

        var state = PlaylistSelectionState.fromSummary(summary, selectAllByDefault = true)
        assertTrue(state.allSelected)
        assertEquals(3, state.selectedCount)

        state = state.toggle("b")
        assertFalse(state.allSelected)
        assertEquals(listOf("https://example.com/a", "https://example.com/c"), state.selectedUrls)

        state = state.invertSelection()
        assertEquals(listOf("https://example.com/b"), state.selectedUrls)

        state = state.deselectAll()
        assertTrue(state.noneSelected)
        assertEquals(0, state.selectedCount)

        state = state.selectAll()
        assertTrue(state.allSelected)
        assertEquals(3, state.selectedCount)
    }
}
