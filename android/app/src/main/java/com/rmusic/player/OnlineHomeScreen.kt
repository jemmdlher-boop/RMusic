package com.rmusic.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.json.JSONObject

@Composable internal fun OnlineHomeScreen(
    state: LibraryState, library: LibraryViewModel, searchVm: ExtensionMusicViewModel,
    online: OnlineMusicViewModel, settings: () -> Unit, search: (String) -> Unit,
    open: (JSONObject) -> Unit, searchModifier: Modifier, openPlaylist: (com.rmusic.player.data.Playlist) -> Unit,
    openAlbum: (com.rmusic.player.data.AlbumGroup) -> Unit
) {
    val providers by searchVm.providers.collectAsStateWithLifecycle()
    val selected by searchVm.selected.collectAsStateWithLifecycle()
    val sections by online.sections.collectAsStateWithLifecycle()
    val notice by online.notice.collectAsStateWithLifecycle()
    var createPlaylist by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    if (createPlaylist) AlertDialog(onDismissRequest = { createPlaylist = false }, title = { Text("Nueva playlist") },
        text = { OutlinedTextField(playlistName, { playlistName = it }, singleLine = true, label = { Text("Nombre") }) },
        confirmButton = { TextButton({ library.createPlaylist(playlistName.trim()); playlistName = ""; createPlaylist = false }, enabled = playlistName.isNotBlank()) { Text("Crear") } },
        dismissButton = { TextButton({ createPlaylist = false }) { Text("Cancelar") } })
    val recent = remember(state.songs, state.recent) { state.songs.sortedByDescending { state.recent[it.id] ?: 0 }.take(6) }
    val artist = recent.firstOrNull()?.artist.orEmpty()
    // A library refresh changes `artist` often. Recommendations are provider
    // based, so do not restart the network feed on each library update.
    LaunchedEffect(selected) { online.load(selected, artist) }
    fun activate(item: JSONObject) {
        when (DownloadSearch.kind(item)) {
            "track" -> {
                val local = DownloadDuplicates.localSong(item, state.songs)
                if (local != null) library.play(local, state.songs)
                else online.play(selected, item) { library.play(it, listOf(it)) }
            }
            "album" -> {
                val local = DownloadDuplicates.localAlbum(item, state.songs)
                if (local != null) openAlbum(local) else open(item)
            }
            "playlist" -> {
                val local = DownloadDuplicates.localPlaylist(item, state.playlists)
                if (local != null) openPlaylist(local) else open(item)
            }
            else -> open(item)
        }
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(18.dp, 16.dp, 18.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("RMusic", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    Text("Hecho para escuchar", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                }
                IconButton(settings) { Icon(Icons.Default.Settings, "Ajustes") }
            }
        }
        item {
            HomeSearchField(searchModifier, search)
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tus playlists", Modifier.weight(1f), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                TextButton({ createPlaylist = true }) { Text("Crear playlist") }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(state.playlists, key = { it.id }) { playlist ->
                    Surface(onClick = { openPlaylist(playlist) }, shape = RMusicStyle.card, color = MaterialTheme.colorScheme.surface, modifier = Modifier.width(180.dp).height(96.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.QueueMusic, null, tint = MaterialTheme.colorScheme.primary)
                            Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (providers.isEmpty()) item {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RMusicStyle.card) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Headphones, null, Modifier.size(36.dp))
                    Text("Tu próximo descubrimiento", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("No hay música disponible por ahora. Inténtalo de nuevo más tarde.")
                    Button(onClick = { online.load(selected, artist, force = true) }) { Text("Reintentar") }
                }
            }
        }
        if (notice.isNotBlank()) item {
            Column { RMusicNotice(notice); TextButton({ online.load(selected, artist, force = true) }) { Text("Volver a cargar") } }
        }
        sections.firstOrNull()?.items?.firstOrNull()?.let { featured ->
            item {
                Surface(onClick = { activate(featured) }, shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Row(Modifier.fillMaxWidth().height(180.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(rememberArtworkRequest(DownloadArtwork.coverUrl(featured), 320), null, Modifier.size(132.dp).clip(RoundedCornerShape(20.dp)), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("DESCUBRE", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Text(featured.optString("name"), fontSize = 21.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                            Icon(if (DownloadSearch.kind(featured) == "track") Icons.Default.PlayCircle else Icons.Default.ArrowForward, "Abrir", Modifier.size(36.dp))
                        }
                    }
                }
            }
        }
        if (recent.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Vuelve a tu música", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                recent.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { song ->
                            Surface(onClick = { library.play(song, recent) }, modifier = Modifier.weight(1f).height(72.dp), shape = RMusicStyle.card, color = MaterialTheme.colorScheme.surface) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AsyncImage(rememberArtworkRequest(song.artworkUri, 160), null, Modifier.size(72.dp), contentScale = ContentScale.Crop)
                                    Text(song.title, Modifier.weight(1f).padding(10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        sections.forEachIndexed { index, section ->
            item(key = "section-$index") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(section.title, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(section.items) { item ->
                            Column(Modifier.width(164.dp).height(230.dp).clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { activate(item) }.padding(8.dp)) {
                                Box(Modifier.size(148.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.MusicNote, null)
                                    AsyncImage(rememberArtworkRequest(DownloadArtwork.coverUrl(item), 320), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                                Text(item.optString("name"), Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text(item.optString("artists").ifBlank { DownloadSearch.label(DownloadSearch.kind(item)) }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keeps typing isolated from the recommendation feed and its artwork. */
@Composable
private fun HomeSearchField(modifier: Modifier = Modifier, search: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it.take(200) },
        modifier = Modifier.fillMaxWidth().then(modifier),
        singleLine = true,
        shape = RoundedCornerShape(32.dp),
        placeholder = { Text("Buscar canción") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { IconButton({ search(query) }) { Icon(Icons.Default.ArrowForward, "Buscar música") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search(query) })
    )
}
