package com.rmusic.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rmusic.player.data.AlbumGroup
import com.rmusic.player.data.Playlist
import com.rmusic.player.data.Song

/** Sections of the library hub, shown as a chip row under its header. */
internal enum class LibrarySection(val label: String, val icon: ImageVector) {
    SONGS("Canciones", Icons.Default.MusicNote),
    ALBUMS("Álbumes", Icons.Default.Album),
    PLAYLISTS("Playlists", Icons.AutoMirrored.Filled.QueueMusic),
    FAVORITES("Favoritos", Icons.Default.Favorite)
}

/** Shared header for the main tabs: large title, short subtitle and trailing actions. */
@Composable
internal fun TabHeader(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 32.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        actions()
    }
}

@Composable
internal fun SettingsButton(openSettings: () -> Unit) {
    FilledTonalIconButton(onClick = openSettings, colors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = Color.White)) {
        Icon(Icons.Default.Settings, "Ajustes")
    }
}

@Composable
internal fun LibraryScreen(
    state: LibraryState, vm: LibraryViewModel, requestedAlbum: AlbumGroup?, openPlaylist: (Playlist) -> Unit,
    openSettings: () -> Unit, permanentlyDelete: (List<Song>) -> Unit
) {
    var section by rememberSaveable { mutableStateOf(LibrarySection.SONGS) }
    LaunchedEffect(requestedAlbum) { if (requestedAlbum != null) section = LibrarySection.ALBUMS }
    val albums = remember(state.songs) { albumGroups(state.songs) }
    val favorites = remember(state.songs, state.favorites) { state.songs.filter { it.id in state.favorites } }
    fun count(item: LibrarySection) = when (item) {
        LibrarySection.SONGS -> state.songs.size
        LibrarySection.ALBUMS -> albums.size
        LibrarySection.PLAYLISTS -> state.playlists.size
        LibrarySection.FAVORITES -> favorites.size
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            TabHeader("Biblioteca", if (state.loading) "Buscando canciones…" else "${state.songs.size} canciones en este teléfono") {
                SettingsButton(openSettings)
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LibrarySection.entries, key = { it.name }) { item ->
                val active = item == section
                FilterChip(
                    selected = active,
                    onClick = { section = item },
                    label = { Text("${item.label}  ${count(item)}", fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal) },
                    leadingIcon = { Icon(item.icon, null, Modifier.size(18.dp)) },
                    shape = RoundedCornerShape(20.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = .38f),
                        labelColor = Color.White.copy(.78f), selectedLabelColor = Color.White,
                        iconColor = Color.White.copy(.62f), selectedLeadingIconColor = Color.White
                    ),
                    border = null
                )
            }
        }
        AnimatedContent(section, Modifier.weight(1f), transitionSpec = { Motion.sharedAxisX(targetState.ordinal > initialState.ordinal) }, label = "sección de biblioteca") {
            when (it) {
                LibrarySection.SONGS -> SelectableSongsScreen(state, vm, permanentlyDelete)
                LibrarySection.ALBUMS -> AlbumsSection(albums, state, vm, requestedAlbum)
                LibrarySection.PLAYLISTS -> PlaylistsSection(state, vm, openPlaylist)
                LibrarySection.FAVORITES -> FavoritesSection(favorites, state, vm)
            }
        }
    }
}

internal fun albumGroups(songs: List<Song>): List<AlbumGroup> =
    songs.groupBy { it.album.lowercase() }.values.map { AlbumGroup(it.first().album, it.first().artist, it) }.sortedBy { it.name.lowercase() }

@Composable
private fun AlbumsSection(albums: List<AlbumGroup>, state: LibraryState, vm: LibraryViewModel, requestedAlbum: AlbumGroup?) {
    var selected by remember(requestedAlbum) { mutableStateOf(requestedAlbum) }
    BackHandler(selected != null) { selected = null }
    AnimatedContent(selected, transitionSpec = { Motion.push(targetState != null) }, label = "álbum") { album ->
    if (album != null) {
        LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ selected = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar") }
                    Column(Modifier.weight(1f)) {
                        Text(album.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${album.artist} · ${album.songs.size} canciones", fontSize = 13.sp, color = Color.White.copy(.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    PlayAllButton { vm.play(album.songs.first(), album.songs) }
                }
            }
            items(album.songs, key = { it.id }) { song -> SongRow(song, state, vm, album.songs) }
        }
    } else if (albums.isEmpty()) {
        EmptyLibraryMessage(Icons.Default.Album, "Aún no hay álbumes", "Los álbumes de tu música local aparecerán aquí.")
    } else {
        LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(albums, key = { it.name.lowercase() }) { item ->
                Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { selected = item }.padding(8.dp)) {
                    Artwork(item.songs.first(), Modifier.fillMaxWidth().aspectRatio(1f), RMusicStyle.artwork)
                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 7.dp))
                    Text(item.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(.62f), fontSize = 13.sp)
                }
            }
        }
    }
    }
}

@Composable
private fun PlaylistsSection(state: LibraryState, vm: LibraryViewModel, openPlaylist: (Playlist) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    val songsById = remember(state.songs) { state.songs.associateBy { it.id } }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(key = "nueva") {
            Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { creating = true }.padding(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(.22f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Add, null, Modifier.size(46.dp))
                }
                Text("Nueva playlist", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 7.dp))
                Text("Crear", color = Color.White.copy(.58f), fontSize = 12.sp)
            }
        }
        items(state.playlists, key = { it.id }) { playlist ->
            val songs = playlist.songIds.mapNotNull(songsById::get)
            Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { openPlaylist(playlist) }.padding(8.dp)) {
                PlaylistCover(songs, Modifier.fillMaxWidth().aspectRatio(1f))
                Text(playlist.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
                Text("${songs.size} canciones", color = Color.White.copy(.58f), fontSize = 12.sp)
            }
        }
    }
    if (creating) PlaylistNameDialog({ creating = false }) { name -> vm.createPlaylist(name.trim()); creating = false }
}

@Composable
private fun FavoritesSection(favorites: List<Song>, state: LibraryState, vm: LibraryViewModel) {
    if (favorites.isEmpty()) {
        EmptyLibraryMessage(Icons.Default.FavoriteBorder, "Sin favoritos todavía", "Toca el corazón de una canción para guardarla aquí.")
        return
    }
    LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${favorites.size} canciones", Modifier.weight(1f), color = Color.White.copy(.68f))
                PlayAllButton { vm.play(favorites.first(), favorites) }
            }
        }
        items(favorites, key = { it.id }) { song -> SongRow(song, state, vm, favorites) }
    }
}

@Composable
private fun PlayAllButton(play: () -> Unit) {
    Surface(onClick = play, color = Color.White, contentColor = Color.Black, shape = CircleShape, modifier = Modifier.size(48.dp).pressScale()) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.PlayArrow, "Reproducir todo", Modifier.size(28.dp)) }
    }
}

@Composable
private fun EmptyLibraryMessage(icon: ImageVector, title: String, detail: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
        Text(detail, color = Color.White.copy(.62f), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
internal fun PlaylistCover(songs: List<Song>, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(.1f))) {
        if (songs.isEmpty()) Icon(Icons.AutoMirrored.Filled.QueueMusic, null, Modifier.size(56.dp).align(Alignment.Center))
        else Column { repeat(2) { row -> Row(Modifier.weight(1f)) { repeat(2) { col ->
            Artwork(songs.getOrNull(row * 2 + col) ?: songs.first(), Modifier.weight(1f).fillMaxHeight(), 0.dp)
        } } } }
    }
}

@Composable
private fun PlaylistNameDialog(dismiss: () -> Unit, accept: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = MaterialTheme.colorScheme.surface.copy(.70f),
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(28.dp),
        title = { Text("Nueva playlist") },
        text = { OutlinedTextField(value, { value = it.take(80) }, singleLine = true, label = { Text("Nombre") }) },
        confirmButton = { TextButton({ accept(value) }, enabled = value.isNotBlank()) { Text("Crear") } },
        dismissButton = { TextButton(dismiss) { Text("Cancelar") } }
    )
}
