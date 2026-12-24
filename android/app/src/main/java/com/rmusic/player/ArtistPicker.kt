package com.rmusic.player

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.rmusic.player.data.TasteProfile
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.engine.NetworkMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun key(item: JSONObject) = TasteProfile.normalize(item.optString("name"))
private fun image(item: JSONObject) = item.optString("image_url").ifBlank { item.optString("cover_url") }

/** Popular artists to start from: Spotify's Home artists plus the ones related to the first of them. */
private fun startingArtists(context: Context): List<JSONObject> {
    val result = LinkedHashMap<String, JSONObject>()
    runCatching {
        val sections = MusicEngine.homeFeed(context).optJSONArray("sections")
        for (i in 0 until (sections?.length() ?: 0)) {
            val items = sections!!.optJSONObject(i)?.optJSONArray("items") ?: continue
            for (j in 0 until items.length()) {
                val item = items.optJSONObject(j) ?: continue
                if (item.optString("item_type") == "artist" && key(item).isNotBlank()) result.putIfAbsent(key(item), item)
            }
        }
    }
    for (seed in result.values.take(3).toList()) {
        if (result.size >= 45) break
        val related = runCatching { MusicEngine.artistPreview(context, seed.optString("id")).optJSONArray("related") }.getOrNull() ?: continue
        for (i in 0 until related.length()) related.optJSONObject(i)?.let { result.putIfAbsent(key(it), it) }
    }
    return result.values.take(60)
}

/**
 * "Elige tus artistas favoritos": the start of the listener's own taste. A grid of artists (popular
 * ones, then those related to each one picked, added right after it) and a search for any other.
 * At least three to continue the first time; it can be skipped, and changed later in Ajustes.
 */
@Composable
internal fun ArtistPickerScreen(firstTime: Boolean, done: (changed: Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val chosen = remember {
        mutableStateListOf<JSONObject>().apply {
            TasteProfile.picked(context).forEach { add(JSONObject().put("id", it.id).put("name", it.name).put("image_url", it.image)) }
        }
    }
    var grid by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<JSONObject>?>(null) }
    // Counts the reconnections: an empty grid or a search that failed is asked for again.
    val network by NetworkMonitor.restored.collectAsStateWithLifecycle()
    // The search that [results] answers; null when it failed.
    var answered by remember { mutableStateOf<String?>(null) }
    BackHandler { done(false) }
    LaunchedEffect(network) {
        if (grid.isNotEmpty()) return@LaunchedEffect
        loading = true
        grid = withContext(Dispatchers.IO) { startingArtists(context) }
        loading = false
    }
    LaunchedEffect(query, network) {
        val text = query.trim()
        if (text.length < 2) { results = null; answered = null; return@LaunchedEffect }
        if (text == answered) return@LaunchedEffect
        delay(350)
        val found = withContext(Dispatchers.IO) { runCatching { MusicEngine.search(context, text, "artists", 24) } }
        results = found.getOrDefault(emptyList())
        answered = text.takeIf { found.isSuccess }
    }
    val chosenKeys = chosen.map(::key).toSet()
    val shown = (results ?: (chosen.toList() + grid)).distinctBy(::key)

    fun toggle(item: JSONObject) {
        val k = key(item)
        if (k in chosenKeys) { chosen.removeAll { key(it) == k }; return }
        chosen += item
        // Artists like the one just picked appear right after it.
        scope.launch {
            val related = withContext(Dispatchers.IO) {
                runCatching { MusicEngine.artistPreview(context, item.optString("id")).optJSONArray("related") }.getOrNull()
            } ?: return@launch
            val present = grid.map(::key).toSet() + chosen.map(::key)
            val extra = (0 until related.length()).mapNotNull { related.optJSONObject(it) }.filter { key(it) !in present }.take(6)
            val at = grid.indexOfFirst { key(it) == k }.let { if (it < 0) 0 else it + 1 }
            grid = grid.take(at) + extra + grid.drop(at)
        }
    }

    val minimum = if (firstTime) 3 else 1
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp)) {
                Text("Elige tus artistas favoritos", fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp)
                Text("Elige al menos $minimum. RMusic aprende tu estilo con ellos y con lo que escuches, y arma tu Inicio.",
                    fontSize = 14.sp, color = Color.White.copy(.68f), modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
                RMusicSearchBar(query, { query = it }, "Busca un artista")
            }
            Box(Modifier.weight(1f)) {
                if (loading && results == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                else if (shown.isEmpty()) Text(when {
                    results != null && answered != null -> "No se encontraron artistas."
                    NetworkMonitor.connected -> "No se pudieron cargar los artistas. Vuelve a intentarlo en un momento."
                    NetworkMonitor.offline -> "Sin conexión. Los artistas aparecerán cuando vuelva."
                    else -> "La red todavía no responde. Los artistas aparecerán en cuanto lo haga."
                }, Modifier.align(Alignment.Center).padding(32.dp), textAlign = TextAlign.Center, color = Color.White.copy(.68f))
                else LazyVerticalGrid(GridCells.Adaptive(104.dp), contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(shown, key = { key(it) }) { item ->
                        val selected = key(item) in chosenKeys
                        val scale by animateFloatAsState(if (selected) 1f else .94f, spring(dampingRatio = .5f, stiffness = 420f), label = "artista elegido")
                        Column(Modifier.clip(MaterialTheme.shapes.medium).clickable(onClickLabel = if (selected) "Quitar" else "Elegir") { toggle(item) }.padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).graphicsLayer { scaleX = scale; scaleY = scale }) {
                                Box(Modifier.fillMaxSize().clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer)
                                    .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
                                    contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Person, null, Modifier.size(36.dp), tint = Color.White.copy(.5f))
                                    AsyncImage(rememberArtworkRequest(image(item), 240), item.optString("name"), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                                if (selected) Box(Modifier.align(Alignment.BottomEnd).size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center) { Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Color.Black) }
                            }
                            Text(item.optString("name"), fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ if (firstTime) TasteProfile.markOnboarded(context); done(false) }) { Text(if (firstTime) "Ahora no" else "Cancelar") }
                Spacer(Modifier.weight(1f))
                Button({
                    TasteProfile.setPicked(context, chosen.toList())
                    TasteProfile.markOnboarded(context)
                    done(true)
                }, enabled = chosen.size >= minimum) {
                    Text(if (chosen.size >= minimum) "Listo · ${chosen.size}" else "Elige ${minimum - chosen.size} más", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
