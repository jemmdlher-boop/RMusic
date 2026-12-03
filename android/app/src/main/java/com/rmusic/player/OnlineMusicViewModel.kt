package com.rmusic.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rmusic.player.engine.MusicEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class HomeFeedSection(val title: String, val items: List<JSONObject>)

internal class OnlineMusicViewModel(app: Application) : AndroidViewModel(app) {
    val sections = MutableStateFlow<List<HomeFeedSection>>(emptyList())
    val loading = MutableStateFlow(false)
    val notice = MutableStateFlow("")
    private var feedJob: Job? = null
    private var feedKey = ""
    private var loadedAt = 0L
    private var lastProvider = ""
    private var lastArtist = ""

    // When Home failed for lack of connection, it reloads by itself as soon as a network is back.
    private val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
    private val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            viewModelScope.launch {
                if (notice.value.isNotBlank() && !loading.value && lastProvider.isNotBlank()) {
                    delay(800) // Let the new network finish coming up.
                    load(lastProvider, lastArtist, force = true)
                }
            }
        }
    }
    init {
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
    }

    fun load(provider: String, artist: String = "", force: Boolean = false) {
        val key = "$provider:$artist"
        if (!force && feedKey == key && (loading.value || android.os.SystemClock.elapsedRealtime() - loadedAt < 300_000L)) return
        feedKey = key
        lastProvider = provider; lastArtist = artist
        feedJob?.cancel()
        // The first Home request is started at launch (MusicEngine.prefetchHomeFeed): adopt it.
        // A blank provider is the screen's first, empty state: it must not use up the prefetched feed.
        val prefetched = if (force || provider.isBlank()) null else MusicEngine.takePrefetchedHomeFeed()
        sections.value = emptyList(); notice.value = ""; loading.value = provider.isNotBlank()
        if (provider.isBlank()) return
        val job = viewModelScope.launch {
            try {
                val content = withContext(Dispatchers.IO) {
                    // The listener's own shelves (PersonalMix) load alongside Spotify's Home.
                    val personal = async { runCatching { PersonalMix.sections(getApplication()) }.getOrDefault(emptyList()) }
                    val feed = runCatching { prefetched?.get() }.getOrNull()
                        ?: runCatching { MusicEngine.homeFeed(getApplication()) }.getOrNull()
                    val raw = feed?.optJSONArray("sections") ?: JSONArray()
                    val shelves = (0 until raw.length()).mapNotNull { index ->
                        val section = raw.getJSONObject(index)
                        val items = section.optJSONArray("items") ?: JSONArray()
                        val normalized = (0 until items.length()).map { i ->
                            JSONObject(items.getJSONObject(i).toString()).apply {
                                put("item_type", optString("item_type").ifBlank { optString("type", "track") })
                            }
                        }.filter { it.optString("id").isNotBlank() && it.optString("item_type") in listOf("track", "album", "artist", "playlist") }
                        normalized.takeIf { it.isNotEmpty() }?.let { HomeFeedSection(section.optString("title", "Descubre"), it.take(20)) }
                    }
                    val general = if (shelves.isNotEmpty() || artist.isBlank()) shelves.take(12) else {
                        ensureActive()
                        val results = MusicEngine.search(getApplication(), artist, null, 12)
                        if (results.isEmpty()) emptyList() else listOf(HomeFeedSection("Explora · $artist", results))
                    }
                    personal.await() + general
                }
                ensureActive()
                sections.value = content
                // The featured song and the first visible ones of each shelf start in under two seconds.
                com.rmusic.player.playback.OnlineQueue.warmLinks(getApplication(), provider, content.flatMap { it.items.take(2) })
                loadedAt = android.os.SystemClock.elapsedRealtime()
                if (content.isEmpty()) notice.value = "No se pudo cargar Inicio. Revisa tu conexión e inténtalo de nuevo."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice.value = "No se pudo cargar Inicio. Revisa tu conexión e inténtalo de nuevo." }
        }
        feedJob = job
        job.invokeOnCompletion { if (feedJob === job) loading.value = false }
    }

    /** Home again from scratch, e.g. after the listener chose their favorite artists. */
    fun refresh() { if (lastProvider.isNotBlank()) load(lastProvider, lastArtist, force = true) }

    fun play(source: String, track: JSONObject, ready: (com.rmusic.player.data.Song) -> Unit) {
        ready(com.rmusic.player.playback.OnlineQueue.song(source, track))
    }

    override fun onCleared() {
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

}
