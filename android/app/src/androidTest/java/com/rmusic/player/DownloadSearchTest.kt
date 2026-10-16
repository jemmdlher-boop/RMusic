package com.rmusic.player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadSearchTest {
    @Test fun unifiedProviderKeepsSpotifyIdentityAndRemainsVisible() {
        val track = JSONObject("""{"id":"69kOkLUCkxIZYexIgSG8rq","name":"Get Lucky","artists":"Daft Punk"}""")
        val provider = JSONObject().put("id", ExtensionRuntime.DEFAULT_PROVIDER)
            .put("display_name", "Spotify Web + YouTube Music")
        assertTrue(isVisibleMusicProvider(provider))
        for (source in listOf("spotify-web", ExtensionRuntime.DEFAULT_PROVIDER)) {
            val stream = ExtensionRuntime.streamRequest(source, track)
            assertEquals(ExtensionRuntime.DEFAULT_PROVIDER, stream.getString("source"))
            assertEquals(track.getString("id"), stream.getString("spotify_id"))
            val download = ExtensionRuntime.downloadRequest("ytmusic-spotiflac", source, track, "best", java.io.File("fixture"), "test")
            assertEquals(ExtensionRuntime.DEFAULT_PROVIDER, download.getString("download_provider"))
            assertEquals(track.getString("id"), download.getString("spotify_id"))
        }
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
