package com.rmusic.player

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.*
import gobackend.Gobackend
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal class ExtensionMusicViewModel(app: Application) : AndroidViewModel(app) {
    private data class CachedSearch(val savedAt: Long, val items: List<JSONObject>)
    private companion object {
        const val SEARCH_CACHE_TTL_MS = 5 * 60 * 1000L
        const val MAX_CACHED_SEARCHES = 12
    }
    val providers = MutableStateFlow<List<JSONObject>>(emptyList())
    val downloadProviders = MutableStateFlow<List<JSONObject>>(emptyList())
    val selected = MutableStateFlow("")
    val query = MutableStateFlow("")
    val hasSearched = MutableStateFlow(false)
    private val preferences = settingsPreferences(app)
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "search_provider") reload(true)
    }
    val filter = MutableStateFlow("all")
    val detailTitle = MutableStateFlow("")
    val detailKind = MutableStateFlow("")
    private val history = mutableListOf<Triple<String, String, List<JSONObject>>>()
    private var openedFromHome = false
    fun openFromHome(item: JSONObject) {
        select(selected.value)
        openedFromHome = true
        open(item)
    }
    fun backToOrigin(): Boolean {
        val returnHome = openedFromHome && history.size <= 1
        back()
        if (returnHome) openedFromHome = false
        return returnHome
    }
    fun back() {
        searching?.cancel()
        requestId = java.util.UUID.randomUUID().toString()
        if (history.isNotEmpty()) { val previous = history.removeAt(history.lastIndex); detailTitle.value = previous.first; detailKind.value = previous.second; tracks.value = previous.third }
        busy.value = false; message.value = ""
    }
    fun open(item: JSONObject) {
        val provider = selected.value
        val kind = DownloadSearch.kind(item)
        if (kind == "track") return
        searching?.cancel()
        val token = java.util.UUID.randomUUID().toString(); requestId = token
        history.add(Triple(detailTitle.value, detailKind.value, tracks.value))
        detailTitle.value = item.optString("name"); detailKind.value = kind; tracks.value = emptyList()
        searching = viewModelScope.launch {
            busy.value = true; message.value = ""
            try {
                val result = withContext(Dispatchers.IO) { JSONObject(Gobackend.getProviderMetadataJSON(provider, kind, item.getString("id"))) }
                if (requestId == token) tracks.value = DownloadSearch.detailItems(result).map { entry ->
                    if (kind == "album" && DownloadSearch.kind(entry) == "track" && entry.optString("album_name").isBlank())
                        JSONObject(entry.toString()).put("album_name", item.optString("name")) else entry
                }
                if (tracks.value.isEmpty()) message.value = "No se encontró contenido para este resultado."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (requestId == token) message.value = "No se pudo abrir este resultado. Revisa tu conexión e inténtalo de nuevo." }
            finally { if (requestId == token) busy.value = false }
        }
    }
    val tracks = MutableStateFlow<List<JSONObject>>(emptyList())
    val message = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    val jobs = MutableStateFlow<List<WorkInfo>>(emptyList())
    val downloadMessage = MutableStateFlow("")
    private val downloadHistory = app.getSharedPreferences("download_history", android.content.Context.MODE_PRIVATE)
    private var allJobs: List<WorkInfo> = emptyList()
    private var downloadBatchJob: Job? = null
    private fun updateVisibleJobs() {
        val hidden = downloadHistory.getStringSet("hidden", emptySet()).orEmpty()
        jobs.value = allJobs.filter { it.id.toString() !in hidden }
    }
    private var searching: Job? = null
    private var requestId = ""
    private val searchCache = LinkedHashMap<String, CachedSearch>()
    private val work = WorkManager.getInstance(app)
    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        viewModelScope.launch { ExtensionRuntime.revision.collect { reload() } }
        viewModelScope.launch { ExtensionRuntime.events.collect { if (it.isNotBlank()) message.value = it } }
        viewModelScope.launch { work.getWorkInfosByTagFlow("extension-download").collect { allJobs = it; updateVisibleJobs() } }
    }
    fun reload(preferDefault: Boolean = false) = viewModelScope.launch {
        try {
            val installed = withContext(Dispatchers.IO) { ExtensionRuntime.installed(getApplication()) }
            providers.value = installed.filter { it.optBoolean("enabled") && it.optBoolean("has_metadata_provider") && isVisibleMusicProvider(it) }
            downloadProviders.value = installed.filter { it.optBoolean("enabled") && it.optBoolean("has_download_provider") }
            if (preferDefault || providers.value.none { it.optString("id") == selected.value }) {
                val preferred = preferences.getString("search_provider", "").orEmpty()
                select((providers.value.firstOrNull { it.optString("id") == preferred } ?: providers.value.firstOrNull())?.optString("id").orEmpty()); filter.value = "all"
            }
        } catch (e: Exception) { message.value = e.message ?: "No se pudo iniciar el motor" }
    }
    fun select(id: String) {
        openedFromHome = false
        searching?.cancel()
        if (requestId.isNotBlank()) Gobackend.cancelExtensionRequestJSON(requestId)
        hasSearched.value = false; message.value = ""
        selected.value = id; tracks.value = emptyList(); busy.value = false; history.clear(); detailTitle.value = ""; detailKind.value = ""; requestId = java.util.UUID.randomUUID().toString()
    }
    fun search(query: String, category: String? = null) {
        val preferred = preferences.getString("search_tab", "all") ?: "all"
        val activeProvider = providers.value.firstOrNull { it.optString("id") == selected.value } ?: return
        val resolved = category ?: if (preferred == "all") "all" else DownloadSearch.categories(activeProvider).firstOrNull { it.first != "all" && DownloadSearch.canonical(it.first) == preferred }?.first ?: "all"
        this.query.value = query; filter.value = resolved
        if (query.trim().length < 2 || selected.value.isEmpty()) return
        select(selected.value)
        hasSearched.value = true
        val provider = selected.value
        val searchOptions = DownloadSearch.options(providers.value.first { it.getString("id") == provider }, resolved)
        val searchKey = "$provider|$resolved|${query.trim().lowercase(java.util.Locale.ROOT)}"
        requestId = java.util.UUID.randomUUID().toString()
        val currentRequest = requestId
        val now = android.os.SystemClock.elapsedRealtime()
        searchCache[searchKey]?.takeIf { now - it.savedAt < SEARCH_CACHE_TTL_MS }?.let { cached ->
            tracks.value = cached.items
            if (cached.items.isEmpty()) message.value = "No se encontraron resultados."
            return
        }
        searching = viewModelScope.launch {
            busy.value = true; message.value = ""
            try {
                val found = withContext(Dispatchers.IO) {
                    val json = Gobackend.customSearchWithExtensionJSONWithRequestID(provider, query.trim().take(200), searchOptions, currentRequest)
                    val values = JSONArray(json)
                    DownloadSearch.items(values)
                }
                if (currentRequest != requestId) return@launch
                tracks.value = found
                searchCache[searchKey] = CachedSearch(android.os.SystemClock.elapsedRealtime(), found)
                while (searchCache.size > MAX_CACHED_SEARCHES) searchCache.remove(searchCache.entries.first().key)
                if (found.isEmpty()) message.value = "No se encontraron resultados."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (currentRequest == requestId) message.value = "No se pudo buscar música. Revisa tu conexión e inténtalo de nuevo." }
            finally { if (currentRequest == requestId) busy.value = false }
        }
    }
    fun verify() = viewModelScope.launch {
        try {
            val raw = withContext(Dispatchers.IO) { Gobackend.getExtensionPendingAuthJSON(selected.value) }
            if (raw.isBlank()) { message.value = "No hay acciones adicionales disponibles en este momento."; return@launch }
            val uri = Uri.parse(JSONObject(raw).getString("auth_url"))
            require(uri.scheme == "https" && !uri.host.isNullOrEmpty())
            getApplication<Application>().startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { message.value = e.message ?: "No se pudo abrir la verificación" }
    }
    fun download(track: JSONObject, quality: String) {
        downloadBatch(listOf(track), selected.value, selected.value, quality)
    }
    fun downloadBatch(songs: List<JSONObject>, source: String, provider: String, quality: String) {
        if (downloadBatchJob?.isActive == true) {
            message.value = "Ya se están preparando las canciones seleccionadas."
            return
        }
        downloadBatchJob = viewModelScope.launch {
            message.value = "Preparando canciones…"
            try {
                val plan = withContext(Dispatchers.IO) {
                    val available = ExtensionRuntime.installed(getApplication())
                        .filter { it.optBoolean("enabled") && it.optBoolean("has_download_provider") }
                    val target = available.firstOrNull { it.optString("id") == provider }?.optString("id")
                        ?: available.firstOrNull { it.optString("id") == "ytmusic-spotiflac" }?.optString("id")
                        ?: available.firstOrNull()?.optString("id")
                    val unique = songs.asSequence()
                        .filter { DownloadSearch.kind(it) == "track" && it.optString("id").isNotBlank() }
                        .distinctBy { it.getString("id") }
                        .toList()
                    if (target.isNullOrBlank() || unique.isEmpty()) {
                        BatchDownloadPlan(available, target, unique.size, emptyList())
                    } else {
                        val context = getApplication<Application>()
                        val local = DownloadDuplicates.library(context)
                        val missing = unique.filterNot { DownloadDuplicates.exists(context, it, local) }
                        missing.forEach { enqueueTrack(it, source, target, quality.ifBlank { "best" }) }
                        BatchDownloadPlan(available, target, unique.size, missing)
                    }
                }
                downloadProviders.value = plan.available
                message.value = when {
                    plan.target.isNullOrBlank() -> "La descarga no está disponible por ahora."
                    plan.total == 0 -> "No hay canciones disponibles para descargar."
                    plan.missing.isEmpty() -> "Ya tienes estas canciones en tu biblioteca. No se descargarán otra vez."
                    plan.total > plan.missing.size -> "${plan.missing.size} canciones añadidas. Se omitieron ${plan.total - plan.missing.size} que ya tienes."
                    plan.missing.size == 1 -> "Canción añadida a la cola."
                    else -> "${plan.missing.size} canciones añadidas a la cola."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = e.message ?: "No se pudieron preparar las descargas."
            }
        }
    }

    private data class BatchDownloadPlan(
        val available: List<JSONObject>,
        val target: String?,
        val total: Int,
        val missing: List<JSONObject>
    )
    private fun enqueueTrack(track: JSONObject, source: String, provider: String, quality: String): Operation {
        val compact = JSONObject()
        listOf("id", "name", "artists", "album_name", "isrc", "spotify_id", "deezer_id", "tidal_id", "qobuz_id")
            .forEach { compact.put(it, track.optString(it).take(500)) }
        compact.put("duration_ms", track.optLong("duration_ms"))
        compact.put("cover_url", DownloadArtwork.coverUrl(track).take(2000))
        val key = DownloadDuplicates.key(track)
        val request = OneTimeWorkRequestBuilder<ExtensionDownloadWorker>()
            .setInputData(workDataOf("provider" to provider, "source" to source, "track" to compact.toString(), "quality" to quality))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (settingsPreferences(getApplication()).getBoolean("wifi_only", false)) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .addTag("extension-download").addTag("title:${track.optString("name").take(80)}").build()
        downloadHistory.edit().putString("request:${request.id}", JSONObject().put("track", compact).put("source", source).put("provider", provider).put("quality", quality).toString()).apply()
        return work.enqueueUniqueWork("extension-$key", ExistingWorkPolicy.KEEP, request)
    }
    fun removeFailed(id: java.util.UUID) {
        if (allJobs.none { it.id == id && (it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED) }) return
        val hidden = downloadHistory.getStringSet("hidden", emptySet()).orEmpty().toMutableSet()
        hidden.add(id.toString())
        downloadHistory.edit().putStringSet("hidden", hidden).remove("request:$id").apply()
        updateVisibleJobs()
    }
    fun retryFailed(id: java.util.UUID) = viewModelScope.launch {
        if (allJobs.none { it.id == id && (it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED) }) return@launch
        val saved = downloadHistory.getString("request:$id", null)
        if (saved == null) {
            downloadMessage.value = "Esta descarga antigua no guardó los datos para reintentar. Busca de nuevo la canción en Inicio."
            return@launch
        }
        try {
            val entry = JSONObject(saved)
            val provider = entry.getString("provider")
            val enabled = withContext(Dispatchers.IO) { ExtensionRuntime.installed(getApplication()).any { it.optString("id") == provider && it.optBoolean("enabled") } }
            check(enabled) { "Activa la extensión de esta descarga antes de reintentar." }
            val operation = enqueueTrack(entry.getJSONObject("track"), entry.getString("source"), provider, entry.getString("quality"))
            withContext(Dispatchers.IO) { operation.result.get() }
            removeFailed(id)
            downloadMessage.value = "Canción añadida de nuevo a En curso."
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { downloadMessage.value = e.message ?: "No se pudo reintentar la descarga." }
    }
    fun cancel(id: java.util.UUID) { Gobackend.cancelDownload(id.toString()); work.cancelWorkById(id) }
    override fun onCleared() { preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener); if (requestId.isNotBlank()) Gobackend.cancelExtensionRequestJSON(requestId); super.onCleared() }
}

@Composable internal fun ExtensionSettingsDialog(provider: JSONObject, close: () -> Unit) {
    val id = provider.getString("id")
    val schema = provider.optJSONArray("settings") ?: JSONArray()
    val fields = (0 until schema.length()).map { schema.getJSONObject(it) }
    val values = remember(id) { mutableStateMapOf<String, String>() }
    var saved by remember(id) { mutableStateOf(JSONObject()) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id) {
        try {
            saved = withContext(Dispatchers.IO) { JSONObject(Gobackend.getExtensionSettingsJSON(id)) }
            fields.forEach { field -> val key = field.getString("key"); values[key] = if (saved.has(key)) saved.optString(key) else field.optString("default", "") }
        } catch (_: Exception) { error = "No se pudieron leer los ajustes" }
        finally { busy = false }
    }
    AlertDialog(onDismissRequest = { if (!busy) close() }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp), title = { Text(provider.optString("display_name")) }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (fields.isEmpty()) item { Text("Este proveedor no tiene ajustes adicionales.") }
            items(fields, key = { it.getString("key") }) { field ->
                val key = field.getString("key"); val label = field.optString("label", key)
                when (field.optString("type")) {
                    "boolean" -> Row { Text(label, Modifier.weight(1f)); Switch(values[key] == "true", { values[key] = it.toString() }, enabled = !busy) }
                    "select" -> Column { Text(label); val options = field.optJSONArray("options") ?: JSONArray()
                        for (i in 0 until options.length()) { val value = options.getString(i); FilterChip(values[key] == value, { values[key] = value }, label = { Text(value) }, enabled = !busy) }
                    }
                    "button" -> TextButton({ scope.launch { busy = true
                        try { withContext(Dispatchers.IO) { Gobackend.invokeExtensionActionJSON(id, field.getString("action")) }; error = "Acción completada" }
                        catch (_: Exception) { error = "No se pudo completar la acción" }
                        finally { busy = false }
                    } }, enabled = !busy) { Text(label) }
                    else -> OutlinedTextField(values[key].orEmpty(), { values[key] = it }, Modifier.fillMaxWidth(), label = { Text(label) }, enabled = !busy, singleLine = true,
                        visualTransformation = if (field.optBoolean("secret")) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
                }
                if (field.optString("description").isNotEmpty()) Text(field.optString("description"), fontSize = 12.sp)
            }
            if (error.isNotEmpty()) item { RMusicNotice(error) }
        }
    }, confirmButton = { TextButton({ scope.launch {
        busy = true
        try {
            val updated = JSONObject(saved.toString())
            fields.filter { it.optString("type") != "button" }.forEach { field ->
                val key = field.getString("key"); val value = values[key].orEmpty()
                check(!field.optBoolean("required") || value.isNotBlank()) { "Completa ${field.optString("label")}" }
                updated.put(key, when (field.optString("type")) { "boolean" -> value.toBoolean(); "number" -> value.toDoubleOrNull() ?: error("Número no válido"); else -> value })
            }
            withContext(Dispatchers.IO) { Gobackend.setExtensionSettingsJSON(id, updated.toString()) }
            close()
        } catch (e: Exception) { error = e.message ?: "No se pudieron guardar los ajustes" }
        finally { busy = false }
    } }, enabled = !busy) { Text("Guardar") } }, dismissButton = { TextButton(close, enabled = !busy) { Text("Cerrar") } })
}
