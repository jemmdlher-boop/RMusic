package com.rmusic.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.rmusic.player.data.TasteProfile
import com.rmusic.player.engine.MusicEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

/**
 * Home's personal shelves, built on the phone from the listener's own taste ([TasteProfile]):
 *
 * - "Mezcla para ti": the most played songs of the listener's top artists, mixed so the artists
 *   they listen to most appear more often, never two songs of one artist in a row.
 * - "Tus artistas": their top artists.
 * - "Artistas que te pueden gustar": artists Spotify relates to several of them that the
 *   listener does not have yet; the more of their artists point to one, the higher it ranks.
 * Each artist costs one request, cached for half an hour.
 */
internal object PersonalMix {
    private const val TAG = "RMusicMix"
    private const val CACHE_MS = 30 * 60 * 1000L
    private val previews = HashMap<String, Pair<Long, JSONObject>>()

    private fun preview(context: Context, id: String): JSONObject? {
        synchronized(previews) { previews[id]?.takeIf { SystemClock.elapsedRealtime() - it.first < CACHE_MS }?.let { return it.second } }
        val value = runCatching { MusicEngine.artistPreview(context, id) }
            .onFailure { Log.w(TAG, "Artista no disponible ($id): ${it.message}") }.getOrNull() ?: return null
        synchronized(previews) { previews[id] = SystemClock.elapsedRealtime() to value }
        return value
    }

    /** The Spotify id of an artist known only by name (from listening), saved in the profile. */
    private fun resolve(context: Context, artist: TasteProfile.Artist): String? {
        if (artist.id.isNotBlank()) return artist.id
        val found = runCatching { MusicEngine.search(context, artist.name, "artists", 5) }.getOrDefault(emptyList())
            .firstOrNull { TasteProfile.normalize(it.optString("name")) == artist.key } ?: return null
        TasteProfile.attach(context, artist.name, found.optString("id"), found.optString("image_url"))
        return found.optString("id")
    }

    suspend fun sections(context: Context): List<HomeFeedSection> = coroutineScope {
        val app = context.applicationContext
        val top = TasteProfile.top(app, 6)
        if (top.isEmpty()) return@coroutineScope emptyList()
        val loaded = top.map { artist -> async { resolve(app, artist)?.let { id -> preview(app, id)?.let { artist to it } } } }.awaitAll().filterNotNull()
        if (loaded.isEmpty()) return@coroutineScope emptyList()
        val result = mutableListOf<HomeFeedSection>()

        // Mix: each artist contributes in proportion to its score; songs alternate artists.
        val total = loaded.sumOf { it.first.score }.coerceAtLeast(1.0)
        val pools = loaded.map { (artist, data) ->
            val tracks = data.optJSONArray("top_tracks")
            val songs = (0 until (tracks?.length() ?: 0)).mapNotNull { tracks!!.optJSONObject(it) }.shuffled()
            val share = (25 * artist.score / total).toInt().coerceIn(2, 8)
            ArrayDeque(songs.take(share))
        }
        val mix = mutableListOf<JSONObject>()
        val seen = HashSet<String>()
        while (pools.any { it.isNotEmpty() } && mix.size < 25) {
            for (pool in pools) {
                val next = pool.removeFirstOrNull() ?: continue
                if (seen.add(next.optString("id"))) mix += JSONObject(next.toString()).put("item_type", "track")
            }
        }
        if (mix.size >= 4) result += HomeFeedSection("Mezcla para ti", mix)

        result += HomeFeedSection("Tus artistas", loaded.map { (artist, data) ->
            JSONObject().put("id", data.optString("id")).put("name", data.optString("name").ifBlank { artist.name })
                .put("item_type", "artist").put("image_url", data.optString("image_url"))
                .put("images", data.optString("image_url")).put("cover_url", data.optString("image_url"))
        })

        // Related artists the listener does not have yet, ranked by how many of theirs point there.
        val known = TasteProfile.knownKeys(app)
        val votes = LinkedHashMap<String, Pair<JSONObject, Int>>()
        loaded.forEach { (_, data) ->
            val related = data.optJSONArray("related") ?: return@forEach
            for (i in 0 until minOf(related.length(), 12)) {
                val item = related.optJSONObject(i) ?: continue
                val key = TasteProfile.normalize(item.optString("name"))
                if (key.isBlank() || key in known) continue
                votes[key] = item to ((votes[key]?.second ?: 0) + 1)
            }
        }
        val discover = votes.values.sortedByDescending { it.second }.take(16).map { JSONObject(it.first.toString()).put("item_type", "artist") }
        if (discover.size >= 3) result += HomeFeedSection("Artistas que te pueden gustar", discover)

        Log.i(TAG, "Inicio personal: ${mix.size} canciones de ${loaded.size} artistas, ${discover.size} por descubrir")
        result
    }
}
