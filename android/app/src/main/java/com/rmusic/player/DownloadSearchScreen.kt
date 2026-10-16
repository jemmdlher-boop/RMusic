package com.rmusic.player

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class DownloadChoice(val songs: List<JSONObject>, val source: String, val provider: String, val quality: String)

internal fun isVisibleMusicProvider(provider: JSONObject): Boolean {
    if (provider.optString("id") == ExtensionRuntime.DEFAULT_PROVIDER) return true
    val id = provider.optString("id").lowercase()
    val name = provider.optString("display_name").lowercase()
    return !id.contains("ytmusic") && !id.contains("youtube") && !name.contains("youtube music")
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable internal fun ExtensionMusicScreen(vm: ExtensionMusicViewModel = viewModel(), close: (() -> Unit)? = null, play: (String, JSONObject, List<JSONObject>) -> Unit) {
    val hasSearched by vm.hasSearched.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val downloadProviders by vm.downloadProviders.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val results by vm.tracks.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val title by vm.detailTitle.collectAsStateWithLifecycle()
    val detailKind by vm.detailKind.collectAsStateWithLifecycle()
    var selecting by remember(results, selected) { mutableStateOf(false) }
    val selectedIds = remember(results, selected) { mutableStateMapOf<String, Boolean>() }
    var preparingSelection by remember(results, selected) { mutableStateOf(false) }
    var preparingCollection by remember(title) { mutableStateOf(false) }
    val selectionScope = rememberCoroutineScope()
    fun toggleSelection(item: JSONObject) {
        val id = item.getString("id")
        if (selectedIds.containsKey(id)) selectedIds.remove(id) else selectedIds[id] = true
        selecting = selectedIds.isNotEmpty()
    }
    val provider = providers.firstOrNull { it.optString("id") == selected }
    var sortMenu by remember { mutableStateOf(false) }
    var order by remember { mutableIntStateOf(0) }
    var quality by remember(selected) { mutableStateOf("") }
    var pending by remember { mutableStateOf<DownloadChoice?>(null) }
    var choosing by remember { mutableStateOf<List<JSONObject>?>(null) }
    var choosingSource by remember { mutableStateOf("") }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val accent = MaterialTheme.colorScheme.primary
    val foreground = MaterialTheme.colorScheme.onSurface
    val qualityOptions = provider?.optJSONArray("quality_options")
    LaunchedEffect(selected, provider) { if (quality.isBlank()) quality = qualityOptions?.optJSONObject(0)?.optString("id").orEmpty() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pending?.let { vm.downloadBatch(it.songs, it.source, it.provider, it.quality) }
        pending = null
    }
    choosing?.let { songs -> DownloadChoiceDialog(songs, choosingSource, downloadProviders, quality, { choosing = null }) { choice ->
        choosing = null
        if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pending = choice; permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else vm.downloadBatch(choice.songs, choice.source, choice.provider, choice.quality)
    } }
    fun search(value: String) { keyboard?.hide(); vm.search(value) }
    fun back() { if (vm.backToOrigin()) close?.invoke() }
    BackHandler(title.isNotBlank() || selecting) {
        if (selecting) { selecting = false; selectedIds.clear() } else back()
    }
    fun itemOrderKey(item: JSONObject) = "${DownloadSearch.kind(item)}:${item.optString("id")}"
    val manualOrder = remember(results) { mutableStateListOf<String>().apply { addAll(results.map(::itemOrderKey)) } }
    val ordered = remember(results, order, manualOrder.toList()) { when (order) {
        1 -> results.sortedBy { it.optString("name").lowercase(java.util.Locale.ROOT) }
        2 -> results.sortedByDescending { it.optString("name").lowercase(java.util.Locale.ROOT) }
        3 -> {
            val positions = manualOrder.withIndex().associate { it.value to it.index }
            results.sortedBy { positions[itemOrderKey(it)] ?: Int.MAX_VALUE }
        }
        else -> results
    } }
    val collectionDetail = title.isNotBlank() && detailKind in setOf("album", "playlist")
    var collectionQuery by remember(title) { mutableStateOf("") }
    val visibleResults = remember(ordered, collectionDetail, collectionQuery) {
        if (!collectionDetail || collectionQuery.isBlank()) ordered else ordered.filter { item ->
            DownloadSearch.kind(item) == "track" && (
                item.optString("name").contains(collectionQuery, ignoreCase = true) ||
                    item.optString("artists").contains(collectionQuery, ignoreCase = true)
                )
        }
    }
    val resultsByKind = remember(visibleResults) {
        listOf("artist", "album", "playlist", "track").associateWith { kind ->
            visibleResults.filter { DownloadSearch.kind(it) == kind }
        }
    }
    val songQueue = resultsByKind.getValue("track")
    val collectionSongs = remember(ordered) { ordered.filter { DownloadSearch.kind(it) == "track" } }
    fun moveOnlineItem(item: JSONObject, direction: Int) {
        val group = resultsByKind[DownloadSearch.kind(item)].orEmpty()
        val position = group.indexOfFirst { itemOrderKey(it) == itemOrderKey(item) }
        val next = group.getOrNull(position + direction) ?: return
        val from = manualOrder.indexOf(itemOrderKey(item))
        val to = manualOrder.indexOf(itemOrderKey(next))
        if (from < 0 || to < 0) return
        val moved = manualOrder[from]
        manualOrder[from] = manualOrder[to]
        manualOrder[to] = moved
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (title.isNotBlank()) IconButton(::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
                else if (close != null) IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver a Inicio") }
                Text(title.ifBlank { "Buscar música" }, Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (collectionDetail) IconButton(onClick = {
                    preparingCollection = true
                    selectionScope.launch {
                        val songs = withContext(Dispatchers.Default) { collectionSongs.map { JSONObject(it.toString()) } }
                        choosingSource = selected
                        choosing = songs
                        preparingCollection = false
                    }
                }, enabled = !busy && !preparingCollection && collectionSongs.isNotEmpty()) {
                    if (preparingCollection) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Download, "Descargar todo")
                }
            }
            Spacer(Modifier.height(12.dp))
            if (collectionDetail) Text(DownloadSearch.label(detailKind), color = foreground.copy(.62f), fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
            ExtensionSearchField(
                vm = vm,
                collectionDetail = collectionDetail,
                collectionQuery = collectionQuery,
                onCollectionQueryChange = { collectionQuery = it },
                keyboard = keyboard,
                accent = accent,
                foreground = foreground,
                onSearch = ::search
            )
        }
        if (hasSearched && title.isBlank()) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 10.dp)) {
                items(DownloadSearch.categories(provider), key = { it.first }) { (id, label) ->
                    FilterChip(filter == id, { vm.search(vm.query.value, id) }, label = { Text(label) }, shape = RoundedCornerShape(24.dp),
                        leadingIcon = { if (id != "all") Icon(resultIcon(DownloadSearch.canonical(id)), null, Modifier.size(18.dp)) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent.copy(.35f), selectedLabelColor = foreground, selectedLeadingIconColor = accent))
                }
            }
        }
        if (provider == null) item { Text("La búsqueda no está disponible por ahora.", Modifier.padding(vertical = 16.dp), color = foreground.copy(.7f)) }
        if (message.isNotBlank()) item { RMusicNotice(message) }
        if (visibleResults.isNotEmpty()) item {
            if (songQueue.isNotEmpty() && selecting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ selecting = !selecting; selectedIds.clear() }) { Text(if (selecting) "Cancelar selección" else "Seleccionar canciones") }
                    if (selecting) TextButton({
                        selectedIds.clear()
                        songQueue.forEach { selectedIds[it.getString("id")] = true }
                    }) { Text("Todas") }
                }
                if (selecting) Button(onClick = {
                    val ids = selectedIds.keys.toSet()
                    preparingSelection = true
                    selectionScope.launch {
                        val songs = withContext(Dispatchers.Default) {
                            songQueue.filter { it.getString("id") in ids }.map { JSONObject(it.toString()) }
                        }
                        choosingSource = selected
                        choosing = songs
                        preparingSelection = false
                    }
                }, enabled = selectedIds.isNotEmpty() && !preparingSelection) {
                    if (preparingSelection) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Descargar seleccionadas (${selectedIds.size})")
                }
            }
        }
        val firstKind = listOf("artist", "album", "playlist", "track").firstOrNull { resultsByKind.getValue(it).isNotEmpty() }
        for (kind in listOf("artist", "album", "playlist", "track")) {
            val group = resultsByKind.getValue(kind)
            if (group.isNotEmpty()) {
                item(key = "heading-$kind") {
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(DownloadSearch.label(kind), Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                        if (kind == firstKind) Box {
                            TextButton({ sortMenu = true }) {
                                Icon(Icons.Default.SwapVert, null, Modifier.size(18.dp))
                                Text("Ordenar")
                            }
                            DropdownMenu(sortMenu, { sortMenu = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.48f), shape = RoundedCornerShape(22.dp)) {
                                listOf("Relevancia", "Nombre A–Z", "Nombre Z–A", "Manual").forEachIndexed { i, label ->
                                    DropdownMenuItem(text = { Text(label) }, onClick = { order = i; sortMenu = false }, trailingIcon = { if (order == i) Icon(Icons.Default.Check, null) })
                                }
                            }
                        }
                    }
                }
                items(group.size, key = { "$kind:${group[it].getString("id")}" }) { index ->
                    val item = group[index]
                    Surface(color = MaterialTheme.colorScheme.surface, shape = RMusicStyle.card, modifier = Modifier.padding(bottom = 8.dp)) {
                        Column {
                            Row(Modifier.fillMaxWidth().height(RMusicStyle.rowHeight).combinedClickable(
                                onClick = { if (kind != "track") vm.open(item) else if (selecting) toggleSelection(item) else play(selected, item, songQueue) },
                                onLongClick = if (kind == "track") ({ toggleSelection(item) }) else null,
                                onLongClickLabel = if (kind == "track") "Seleccionar canción" else null
                            ).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.requiredSize(RMusicStyle.coverSize).clip(if (kind == "artist") CircleShape else RoundedCornerShape(RMusicStyle.artwork)).background(foreground.copy(.08f)), contentAlignment = Alignment.Center) {
                                    Icon(resultIcon(kind), null, tint = foreground.copy(.5f))
                                    AsyncImage(rememberArtworkRequest(DownloadArtwork.coverUrl(item), 144), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text(item.optString("name"), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                    Text(if (kind == "artist") "Artista" else item.optString("artists").ifBlank { DownloadSearch.label(kind) }, color = foreground.copy(.6f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (kind == "track" && selecting) Checkbox(checked = item.getString("id") in selectedIds, onCheckedChange = { toggleSelection(item) })
                                else {
                                    if (kind != "track") Icon(Icons.Default.ChevronRight, "Abrir ${item.optString("name")}", tint = foreground.copy(.65f))
                                    else IconButton({ play(selected, item, songQueue) }) { Icon(Icons.Default.PlayArrow, "Escuchar ${item.optString("name")}", tint = accent) }
                                    if (order == 3) Column {
                                        IconButton(onClick = { moveOnlineItem(item, -1) }, enabled = index > 0, modifier = Modifier.size(28.dp)) {
                                            Icon(Icons.Default.KeyboardArrowUp, "Subir ${item.optString("name")}")
                                        }
                                        IconButton(onClick = { moveOnlineItem(item, 1) }, enabled = index < group.lastIndex, modifier = Modifier.size(28.dp)) {
                                            Icon(Icons.Default.KeyboardArrowDown, "Bajar ${item.optString("name")}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Collects typed text locally so a keystroke does not recompose result rows. */
@Composable
private fun ExtensionSearchField(
    vm: ExtensionMusicViewModel,
    collectionDetail: Boolean,
    collectionQuery: String,
    onCollectionQueryChange: (String) -> Unit,
    keyboard: androidx.compose.ui.platform.SoftwareKeyboardController?,
    accent: Color,
    foreground: Color,
    onSearch: (String) -> Unit
) {
    val normalQuery by vm.query.collectAsStateWithLifecycle()
    val searchText = if (collectionDetail) collectionQuery else normalQuery
    OutlinedTextField(
        value = searchText,
        onValueChange = { value ->
            if (collectionDetail) onCollectionQueryChange(value.take(200))
            else vm.query.value = value.take(200)
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(if (collectionDetail) "Buscar en esta colección" else "Canción, álbum o artista") },
        shape = RoundedCornerShape(28.dp),
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = {
            if (searchText.isNotEmpty()) IconButton({
                if (collectionDetail) onCollectionQueryChange("")
                else {
                    vm.query.value = ""
                    vm.select(vm.selected.value)
                }
            }) { Icon(Icons.Default.Close, "Borrar búsqueda") }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            if (collectionDetail) keyboard?.hide() else onSearch(normalQuery)
        }),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = foreground.copy(.08f),
            focusedContainerColor = foreground.copy(.11f),
            unfocusedBorderColor = foreground.copy(.12f),
            focusedBorderColor = accent
        )
    )
}

private fun resultIcon(kind: String) = when (kind) { "artist" -> Icons.Default.Person; "album" -> Icons.Default.Album; "playlist" -> Icons.Default.QueueMusic; else -> Icons.Default.MusicNote }

@Composable internal fun DownloadChoiceDialog(
    songs: List<JSONObject>, source: String, providers: List<JSONObject>, preferredQuality: String,
    close: () -> Unit, confirm: (DownloadChoice) -> Unit
) {
    val available = providers.filter { it.optBoolean("has_download_provider") }
    val target = available.firstOrNull { it.optString("id") == source }?.optString("id")
        ?: available.firstOrNull { it.optString("id") == ExtensionRuntime.DEFAULT_PROVIDER }?.optString("id")
        ?: available.firstOrNull()?.optString("id").orEmpty()
    val provider = available.firstOrNull { it.optString("id") == target }
    val options = provider?.optJSONArray("quality_options")
    val qualities = (0 until (options?.length() ?: 0)).map { options!!.getJSONObject(it) }
    var selectedQuality by remember(target) { mutableStateOf(qualities.firstOrNull { it.optString("id") == preferredQuality }?.optString("id") ?: qualities.firstOrNull()?.optString("id") ?: "best") }
    AlertDialog(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp),
        title = { Text(if (songs.size == 1) "Descargar canción" else "Descargar canciones") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 420.dp)) {
                item { Text(if (songs.size == 1) songs.first().optString("name") else "Se añadirán ${songs.size} canciones a la cola.") }
                if (available.isEmpty()) item { Text("La descarga no está disponible por ahora.") }
                else {
                    if (qualities.isNotEmpty()) item { Text("Calidad", fontWeight = FontWeight.SemiBold) }
                    items(qualities, key = { it.getString("id") }) { option ->
                        FilterChip(selected = selectedQuality == option.getString("id"), onClick = { selectedQuality = option.getString("id") }, label = { Text(option.optString("label")) }, shape = RoundedCornerShape(20.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { confirm(DownloadChoice(songs, source, target, selectedQuality)) }, enabled = provider != null && songs.isNotEmpty()) { Text("Descargar") } },
        dismissButton = { TextButton(close) { Text("Cancelar") } })
}
