package com.rmusic.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import gobackend.Gobackend
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class HomeFeedSection(val title: String, val items: List<JSONObject>)

internal class OnlineMusicViewModel(app: Application) : AndroidViewModel(app) {
    val sections = MutableStateFlow<List<HomeFeedSection>>(emptyList())
    val loading = MutableStateFlow(false)
    val notice = MutableStateFlow("")
    private var feedJob: Job? = null
    private var feedToken = ""
    private var feedKey = ""
    private var loadedAt = 0L

    fun load(provider: String, artist: String = "", force: Boolean = false) {
        val key = "$provider:$artist"
        if (!force && feedKey == key && (loading.value || android.os.SystemClock.elapsedRealtime() - loadedAt < 300_000L)) return
        feedKey = key
        feedJob?.cancel()
        if (feedToken.isNotBlank()) Gobackend.cancelExtensionRequestJSON(feedToken)
        val token = UUID.randomUUID().toString(); feedToken = token
        sections.value = emptyList(); notice.value = ""; loading.value = provider.isNotBlank()
        if (provider.isBlank()) return
        feedJob = viewModelScope.launch {
            try {
                val content = withContext(Dispatchers.IO) {
                    val feed = runCatching { JSONObject(Gobackend.getExtensionHomeFeedJSONWithRequestID(provider, token)) }.getOrNull()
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
                    if (shelves.isNotEmpty() || artist.isBlank()) shelves.take(12) else {
                        ensureActive()
                        val results = DownloadSearch.items(JSONArray(Gobackend.customSearchWithExtensionJSONWithRequestID(provider, artist, "{\"limit\":12}", token)))
                        if (results.isEmpty()) emptyList() else listOf(HomeFeedSection("Explora · $artist", results))
                    }
                }
                if (feedToken == token) {
                    sections.value = content
                    loadedAt = android.os.SystemClock.elapsedRealtime()
                    if (content.isEmpty()) notice.value = "No hay recomendaciones disponibles por ahora. Puedes buscar música de forma manual."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (feedToken == token) notice.value = "No se pudo cargar Inicio. Revisa tu conexión e inténtalo de nuevo." }
            finally { if (feedToken == token) loading.value = false }
        }
    }

    fun play(source: String, track: JSONObject, ready: (com.rmusic.player.data.Song) -> Unit) {
        ready(com.rmusic.player.playback.OnlineQueue.song(source, track))
    }

    override fun onCleared() {
        if (feedToken.isNotBlank()) Gobackend.cancelExtensionRequestJSON(feedToken)
        super.onCleared()
    }
}
