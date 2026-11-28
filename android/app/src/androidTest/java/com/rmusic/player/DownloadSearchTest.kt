package com.rmusic.player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.engine.YouTubeMusic

@RunWith(AndroidJUnit4::class)
class DownloadSearchTest {
    @Test fun builtInEngineIsVisibleAndOffersEveryCategory() {
        assertTrue(isVisibleMusicProvider(MusicEngine.provider))
        assertEquals(listOf("all", "tracks", "albums", "artists", "playlists"), DownloadSearch.categories(MusicEngine.provider).map { it.first })
        assertTrue(MusicEngine.provider.optBoolean("has_download_provider"))
        assertTrue(MusicEngine.isSource("spotify-web") && MusicEngine.isSource(MusicEngine.SOURCE))
    }
    @Test fun matchesTheSameRecordingOnly() {
        val rows = listOf(
            YouTubeMusic.Row("aaaaaaaaaaa", "Get Lucky (Live)", "Daft Punk", 600_000),
            YouTubeMusic.Row("bbbbbbbbbbb", "Get Lucky", "Daft Punk, Pharrell Williams", 248_000),
            YouTubeMusic.Row("ccccccccccc", "Lose Yourself to Dance", "Daft Punk", 353_000))
        assertEquals(listOf("bbbbbbbbbbb"), YouTubeMusic.matches("Get Lucky", "Daft Punk", 248_413, rows))
    }
    @Test fun respectsProviderFiltersAndKeepsMixedResults() {
        val provider = JSONObject("""{"search_behavior":{"filters":[{"id":"songs"},{"id":"albums"},{"id":"artists"}]}}""")
        assertEquals(listOf("all", "songs", "albums", "artists"), DownloadSearch.categories(provider).map { it.first })
        assertFalse(JSONObject(DownloadSearch.options(provider, "all")).has("filter"))
        assertEquals("songs", JSONObject(DownloadSearch.options(provider, "songs")).getString("filter"))
        val mixed = JSONArray("""[{"id":"1","item_type":"artist"},{"id":"1","item_type":"album"},{"id":"1","item_type":"track"},{"id":"1","item_type":"track"}]""")
        assertEquals(3, DownloadSearch.items(mixed).size)
    }
    @Test fun detailAlbumsRemainNavigableAndTracksRemainDownloadable() {
        val response = JSONObject("""{"albums":[{"id":"album-1"}],"releases":[{"id":"album-1"}],"top_tracks":[{"id":"song-1"}]}""")
        val values = DownloadSearch.detailItems(response)
        assertEquals(2, values.size)
        assertEquals("album", DownloadSearch.kind(values[0]))
        assertEquals("track", DownloadSearch.kind(values[1]))
    }
}
