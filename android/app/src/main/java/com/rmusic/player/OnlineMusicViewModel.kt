package com.rmusic.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.engine.NetworkMonitor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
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

    // When Home fails it reloads by itself: each time the connection comes back (NetworkMonitor), and
    // a few more times, further and further apart, while there is a network but nothing answers yet.
    private var failed = false
    private var retries = 0
    private var retryJob: Job? = null
    init {
        NetworkMonitor.start(app)
        viewModelScope.launch {
            NetworkMonitor.restored.drop(1).collect {
                retries = 0
                // A load still in progress decides when it ends: if it fails, it is repeated shortly after.
                if (failed && !loading.value) reload()
            }
        }
    }

    private fun reload() { if (lastProvider.isNotBlank()) load(lastProvider, lastArtist, force = true) }

    private fun loadFailed() {
        failed = true
        // Nothing to try without a network; its return starts the reload.
        if (NetworkMonitor.offline) return
        val wait = RETRY_DELAYS_MS[retries.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
        retries++
        retryJob = viewModelScope.launch { delay(wait); if (failed && !loading.value) reload() }
    }

    fun load(provider: String, artist: String = "", force: Boolean = false) {
        val key = "$provider:$artist"
        if (!force && feedKey == key && !failed && (loading.value || android.os.SystemClock.elapsedRealtime() - loadedAt < 300_000L)) return
        // A reload keeps what is on screen until its replacement arrives, so losing the connection
        // never empties a Home that had already loaded.
        if (provider != lastProvider) sections.value = emptyList()
        feedKey = key
        lastProvider = provider; lastArtist = artist
        feedJob?.cancel(); retryJob?.cancel()
        failed = false
        // The first Home request is started at launch (MusicEngine.prefetchHomeFeed): adopt it.
        // A blank provider is the screen's first, empty state: it must not use up the prefetched feed.
        val prefetched = if (force || provider.isBlank()) null else MusicEngine.takePrefetchedHomeFeed()
        // "No connection" must not stay on screen while the connection that came back is being used.
        if (sections.value.isEmpty() || notice.value.isBlank()) notice.value = ""
        else if (!NetworkMonitor.offline) notice.value = "Actualizando Inicio…"
        loading.value = provider.isNotBlank()
        if (provider.isBlank()) return
        val job = viewModelScope.launch {
            try {
                val (content, complete) = withContext(Dispatchers.IO) {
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
                        val results = runCatching { MusicEngine.search(getApplication(), artist, null, 12) }.getOrDefault(emptyList())
                        if (results.isEmpty()) emptyList() else listOf(HomeFeedSection("Explora · $artist", results))
                    }
                    // The listener's own shelves can come from memory while the catalog does not answer.
                    personal.await() + general to (feed != null)
                }
                ensureActive()
                if (content.isNotEmpty() && (complete || sections.value.isEmpty())) sections.value = content
                // The featured song and the first visible ones of each shelf start in under two seconds.
                com.rmusic.player.playback.OnlineQueue.warmLinks(getApplication(), provider, content.flatMap { it.items.take(2) })
                if (complete && content.isNotEmpty()) {
                    loadedAt = android.os.SystemClock.elapsedRealtime()
                    retries = 0
                    notice.value = ""
                } else {
                    notice.value = failureNotice()
                    loadFailed()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice.value = failureNotice(); loadFailed() }
        }
        feedJob = job
        job.invokeOnCompletion { if (feedJob === job) loading.value = false }
    }

    /** Blames the connection only when the phone really has none. */
    private fun failureNotice() = when {
        NetworkMonitor.offline -> "No hay conexión a internet. Inicio se actualizará solo cuando vuelva."
        !NetworkMonitor.connected -> "La red todavía no responde. Inicio se volverá a intentar solo."
        else -> "No se pudo cargar Inicio. Se volverá a intentar solo en un momento."
    }

    /** Home again from scratch, e.g. after the listener chose their favorite artists. */
    fun refresh() {
        sections.value = emptyList()
        retries = 0
        reload()
    }

    fun play(source: String, track: JSONObject, ready: (com.rmusic.player.data.Song) -> Unit) {
        ready(com.rmusic.player.playback.OnlineQueue.song(source, track))
    }

    private companion object {
        val RETRY_DELAYS_MS = longArrayOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L, 300_000L)
    }
}
