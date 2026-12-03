package com.rmusic.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rmusic.player.data.AlbumGroup
import com.rmusic.player.data.Playlist
import com.rmusic.player.data.Song
import java.text.Normalizer
import java.util.Locale

/** Sections of the library hub, shown as a chip row under its header. */
internal enum class LibrarySection(val label: String, val icon: ImageVector) {
    SONGS("Canciones", Icons.Default.MusicNote),
    DOWNLOADED("Descargadas", Icons.Default.DownloadDone),
    ALBUMS("Álbumes", Icons.Default.Album),
    ARTISTS("Artistas", Icons.Default.Person),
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

/** An artist of the library: songs on the phone (and saved online ones) by that artist. */
internal data class ArtistGroup(val name: String, val songs: List<Song>, val albums: List<AlbumGroup>)

@Composable
internal fun LibraryScreen(
    state: LibraryState, vm: LibraryViewModel, requestedAlbum: AlbumGroup?, openPlaylist: (Playlist) -> Unit,
    openSettings: () -> Unit, permanentlyDelete: (List<Song>) -> Unit
) {
    var section by rememberSaveable { mutableStateOf(LibrarySection.SONGS) }
    LaunchedEffect(requestedAlbum) { if (requestedAlbum != null) section = LibrarySection.ALBUMS }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val leads = remember(state.songs) { leadArtists(state.songs) }
    val albums = remember(state.songs, leads) { albumGroups(state.songs, leads) }
    val artists = remember(state.songs, albums, leads) { artistGroups(state.songs, albums, leads) }
    val downloaded = remember(state.songs) { state.songs.filter { it.isRMusicDownload }.sortedByDescending { it.dateAdded } }
    val favorites = remember(state.songs, state.favorites) { state.songs.filter { it.id in state.favorites } }
    fun count(item: LibrarySection) = when (item) {
        LibrarySection.SONGS -> state.songs.size
        LibrarySection.DOWNLOADED -> downloaded.size
        LibrarySection.ALBUMS -> albums.size
        LibrarySection.ARTISTS -> artists.size
        LibrarySection.PLAYLISTS -> state.playlists.size
        LibrarySection.FAVORITES -> favorites.size
    }
    // The search box filters the section on screen (Canciones has its own search).
    val filter = if (searching) query.trim() else ""
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            TabHeader("Biblioteca", if (state.loading) "Buscando canciones…" else "${state.songs.size} canciones · ${albums.size} álbumes") {
                if (section != LibrarySection.SONGS) IconButton({ searching = !searching; if (!searching) query = "" }) {
                    Icon(if (searching) Icons.Default.Close else Icons.Default.Search, if (searching) "Cerrar búsqueda" else "Buscar en la biblioteca")
                }
                SettingsButton(openSettings)
            }
            AnimatedVisibility(searching && section != LibrarySection.SONGS, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                RMusicSearchBar(query, { query = it }, "Buscar en ${section.label.lowercase(Locale.getDefault())}",
                    Modifier.padding(bottom = 4.dp))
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
                LibrarySection.DOWNLOADED -> DownloadedSection(downloaded.filter { song -> song.matches(filter) }, state, vm, permanentlyDelete)
                LibrarySection.ALBUMS -> AlbumsSection(albums.filter { album -> filter.isBlank() || matches(album.name, filter) || matches(album.artist, filter) },
                    state, vm, requestedAlbum)
                LibrarySection.ARTISTS -> ArtistsSection(artists.filter { artist -> matches(artist.name, filter) }, state, vm)
                LibrarySection.PLAYLISTS -> PlaylistsSection(state, vm, openPlaylist, filter)
                LibrarySection.FAVORITES -> FavoritesSection(favorites.filter { song -> song.matches(filter) }, state, vm)
            }
        }
    }
}

// ---------------------------------------------------------------- grouping

private fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    .lowercase(Locale.ROOT).trim()
private fun matches(value: String, query: String) = query.isBlank() || normalized(value).contains(normalized(query))
private fun Song.matches(query: String) = query.isBlank() || matches(title, query) || matches(artist, query) || matches(album, query)

// Separators of a credit: "A, B", "A & B", "A x B", "A y B", "A con B", "A feat. B", "A ft B", "A / B".
private val CREDIT_SPLIT = Regex("\\s*(?:,|&|/|;|\\s(?:x|y|con|and|feat\\.?|ft\\.?|featuring)\\s)\\s*", RegexOption.IGNORE_CASE)

/** Every artist credited on a song, in order ("Peso Pluma, Natanael Cano" → both). */
internal fun creditedArtists(artist: String): List<String> =
    artist.split(CREDIT_SPLIT).map { it.trim() }.filter { it.isNotBlank() }.ifEmpty { listOf(artist.trim()) }

/** The first credited artist ("Peso Pluma, Natanael Cano" → "Peso Pluma"). */
internal fun mainArtist(artist: String): String = creditedArtists(artist).first()

/**
 * The artist each song belongs to in the library: of the artists credited on it, the one with the
 * most songs in the whole library (its "biggest" artist), the first credited on a tie. So
 * "Gabito Ballesteros, Natanael Cano" and "Natanael Cano, Gabito Ballesteros" both go to whichever
 * of them you have more songs of, and spelling or accents ("FUERZA REGIDA") never split an artist.
 */
internal fun leadArtists(songs: List<Song>): Map<Long, String> {
    val credits = songs.associate { it.id to creditedArtists(it.artist) }
    val count = HashMap<String, Int>()
    val spelling = HashMap<String, MutableMap<String, Int>>()
    credits.values.forEach { names -> names.distinctBy(::normalized).forEach { name ->
        val key = normalized(name)
        count[key] = (count[key] ?: 0) + 1
        spelling.getOrPut(key) { HashMap() }.merge(name, 1, Int::plus)
    } }
    // The most used spelling of each artist is the one shown.
    val shown = spelling.mapValues { (_, names) -> names.maxByOrNull { it.value }!!.key }
    return credits.mapValues { (_, names) ->
        val best = names.withIndex().maxWithOrNull(compareBy<IndexedValue<String>> { count[normalized(it.value)] ?: 0 }.thenByDescending { it.index })!!.value
        shown[normalized(best)] ?: best
    }
}

/** Album order: by disc and track number from the tags, then by title. */
internal fun albumOrder(songs: List<Song>) = songs.sortedWith(compareBy<Song>({ if (it.track > 0) it.track else Int.MAX_VALUE }, { it.title.lowercase() }))

/**
 * Albums of the library. Two different records with the same name ("Greatest Hits") stay apart:
 * an album is its name plus its lead artist (see [leadArtists]); collaborations on a record still
 * join it, because they share that artist.
 */
internal fun albumGroups(songs: List<Song>, leads: Map<Long, String> = leadArtists(songs)): List<AlbumGroup> {
    fun lead(song: Song) = leads[song.id] ?: mainArtist(song.artist)
    val byName = songs.filter { it.album.isNotBlank() && it.album != "Sin album" }.groupBy { normalized(it.album) }
    val groups = byName.values.flatMap { sameName ->
        val byArtist = sameName.groupBy { normalized(lead(it)) }
        if (byArtist.size == 1) listOf(sameName)
        else {
            // A compilation ("Varios artistas") has many artists with one song each: keep it whole.
            val largest = byArtist.values.maxOf { it.size }
            if (largest <= 1 && sameName.size >= 4) listOf(sameName) else byArtist.values.toList()
        }
    }
    val withoutAlbum = songs.filter { it.album.isBlank() || it.album == "Sin album" }
    return (groups + if (withoutAlbum.isEmpty()) emptyList() else listOf(withoutAlbum)).map { group ->
        val artist = group.groupingBy { lead(it) }.eachCount().maxByOrNull { it.value }?.key ?: group.first().artist
        AlbumGroup(group.first().album.ifBlank { "Sin album" }, artist, albumOrder(group))
    }.sortedBy { it.name.lowercase() }
}

/** Artists of the library: each song under its lead artist, with that artist's albums. */
internal fun artistGroups(songs: List<Song>, albums: List<AlbumGroup>, leads: Map<Long, String> = leadArtists(songs)): List<ArtistGroup> =
    songs.filter { it.artist.isNotBlank() && it.artist != "Artista desconocido" && it.artist != "<unknown>" }
        .groupBy { normalized(leads[it.id] ?: mainArtist(it.artist)) }.values
        .map { group ->
            val name = leads[group.first().id] ?: mainArtist(group.first().artist)
            ArtistGroup(name, group.sortedBy { it.title.lowercase() },
                albums.filter { normalized(it.artist) == normalized(name) && it.name != "Sin album" })
        }.sortedBy { it.name.lowercase() }

private fun durationText(songs: List<Song>): String {
    val minutes = songs.sumOf { it.duration } / 60_000
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
}

private fun playShuffled(vm: LibraryViewModel, songs: List<Song>) {
    if (songs.isEmpty()) return
    val shuffled = songs.shuffled()
    vm.play(shuffled.first(), shuffled)
}

// ---------------------------------------------------------------- shared pieces

/** Big header of an album, artist or list: cover, name, details and play / shuffle. */
@Composable
private fun CollectionHeader(title: String, subtitle: String, songs: List<Song>, back: (() -> Unit)?, vm: LibraryViewModel,
                             round: Boolean = false, cover: @Composable (Modifier) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (back != null) Row(Modifier.fillMaxWidth()) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar") }
        }
        cover(Modifier.size(190.dp).clip(if (round) CircleShape else RoundedCornerShape(22.dp)))
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
        Text(subtitle, fontSize = 14.sp, color = Color.White.copy(.65f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp))
        // Each button takes half the width and one line, so large fonts never squeeze them.
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ songs.firstOrNull()?.let { vm.play(it, songs) } }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = songs.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp))
                Text("Reproducir", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton({ playShuffled(vm, songs) }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = songs.isNotEmpty()) {
                Icon(Icons.Default.Shuffle, null); Spacer(Modifier.width(6.dp))
                Text("Aleatorio", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Count, total time and the play / shuffle buttons above a list. */
@Composable
private fun ListActions(text: String, songs: List<Song>, vm: LibraryViewModel) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), color = Color.White.copy(.68f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton({ playShuffled(vm, songs) }, Modifier.size(44.dp)) { Icon(Icons.Default.Shuffle, "Aleatorio") }
        PlayAllButton { songs.firstOrNull()?.let { vm.play(it, songs) } }
    }
}

@Composable
private fun SortChips(options: List<String>, selected: Int, change: (Int) -> Unit) {
    Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { index, label ->
            FilterChip(selected == index, { change(index) }, label = { Text(label, fontSize = 13.sp) }, shape = RoundedCornerShape(16.dp))
        }
    }
}

// ---------------------------------------------------------------- sections

@Composable
private fun DownloadedSection(songs: List<Song>, state: LibraryState, vm: LibraryViewModel, delete: (List<Song>) -> Unit) {
    if (songs.isEmpty()) {
        EmptyLibraryMessage(Icons.Default.DownloadDone, "Aún no hay descargas", "Las canciones que descargues con RMusic aparecerán aquí, guardadas en Música / RMusic.")
        return
    }
    val megabytes = songs.sumOf { it.size } / (1024.0 * 1024.0)
    LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            ListActions("${songs.size} canciones · ${durationText(songs)} · ${if (megabytes >= 1024) "%.1f GB".format(megabytes / 1024) else "%.0f MB".format(megabytes)}", songs, vm)
            Text("Mantén presionada una canción para borrarla del teléfono.", fontSize = 12.sp, color = Color.White.copy(.5f),
                modifier = Modifier.padding(bottom = 6.dp))
        }
        items(songs, key = { it.id }) { song -> SongRow(song, state, vm, songs, delete = { delete(listOf(song)) }) }
    }
}

@Composable
private fun AlbumsSection(albums: List<AlbumGroup>, state: LibraryState, vm: LibraryViewModel, requestedAlbum: AlbumGroup?) {
    var selected by remember(requestedAlbum) { mutableStateOf(requestedAlbum) }
    var order by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(selected != null) { selected = null }
    AnimatedContent(selected, transitionSpec = { Motion.push(targetState != null) }, label = "álbum") { album ->
        if (album != null) AlbumDetail(album, state, vm) { selected = null }
        else if (albums.isEmpty()) EmptyLibraryMessage(Icons.Default.Album, "Aún no hay álbumes", "Los álbumes de tu música aparecerán aquí.")
        else {
            val sorted = when (order) {
                1 -> albums.sortedBy { it.artist.lowercase() }
                2 -> albums.sortedByDescending { group -> group.songs.maxOf { it.dateAdded } }
                else -> albums
            }
            LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) { SortChips(listOf("Nombre", "Artista", "Recientes"), order) { order = it } }
                items(sorted, key = { it.name.lowercase() + "|" + it.artist.lowercase() }) { item ->
                    Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { selected = item }.padding(8.dp)) {
                        Artwork(item.songs.first(), Modifier.fillMaxWidth().aspectRatio(1f), RMusicStyle.artwork, sizePx = 360)
                        Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 7.dp))
                        Text("${item.artist} · ${item.songs.size}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(.62f), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumDetail(album: AlbumGroup, state: LibraryState, vm: LibraryViewModel, back: () -> Unit) {
    val songs = remember(album) { albumOrder(album.songs) }
    LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            CollectionHeader(album.name, "${album.artist} · ${songs.size} canciones · ${durationText(songs)}", songs, back, vm) { modifier ->
                Artwork(songs.first(), modifier, 22.dp, sizePx = 600)
            }
        }
        items(songs, key = { it.id }) { song -> SongRow(song, state, vm, songs) }
    }
}

@Composable
private fun ArtistsSection(artists: List<ArtistGroup>, state: LibraryState, vm: LibraryViewModel) {
    var selected by remember { mutableStateOf<ArtistGroup?>(null) }
    var album by remember { mutableStateOf<AlbumGroup?>(null) }
    BackHandler(selected != null) { if (album != null) album = null else selected = null }
    AnimatedContent(selected to album, transitionSpec = { Motion.push(targetState.first != null) }, label = "artista") { (artist, openAlbum) ->
        when {
            openAlbum != null -> AlbumDetail(openAlbum, state, vm) { album = null }
            artist != null -> LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                item {
                    CollectionHeader(artist.name, "${artist.songs.size} canciones · ${artist.albums.size} álbumes", artist.songs, { selected = null }, vm, round = true) { modifier ->
                        Artwork(artist.songs.first(), modifier, 95.dp, sizePx = 600)
                    }
                }
                if (artist.albums.isNotEmpty()) item {
                    Text("Álbumes", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(artist.albums, key = { it.name.lowercase() }) { item ->
                            Column(Modifier.width(140.dp).clip(RMusicStyle.card).clickable { album = item }.padding(4.dp)) {
                                Artwork(item.songs.first(), Modifier.size(132.dp), RMusicStyle.artwork, sizePx = 320)
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                                Text("${item.songs.size} canciones", color = Color.White.copy(.6f), fontSize = 12.sp)
                            }
                        }
                    }
                    Text("Canciones", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                }
                items(artist.songs, key = { it.id }) { song -> SongRow(song, state, vm, artist.songs) }
            }
            artists.isEmpty() -> EmptyLibraryMessage(Icons.Default.Person, "Aún no hay artistas", "Los artistas de tu música aparecerán aquí.")
            else -> LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(artists, key = { it.name.lowercase() }) { item ->
                    Column(Modifier.clip(RMusicStyle.card).clickable { selected = item }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Artwork(item.songs.first(), Modifier.fillMaxWidth().aspectRatio(1f), 999.dp, sizePx = 320)
                        Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 7.dp))
                        Text("${item.songs.size} canciones", color = Color.White.copy(.6f), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistsSection(state: LibraryState, vm: LibraryViewModel, openPlaylist: (Playlist) -> Unit, filter: String) {
    var creating by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Playlist?>(null) }
    var renaming by remember { mutableStateOf<Playlist?>(null) }
    var deleting by remember { mutableStateOf<Playlist?>(null) }
    val songsById = remember(state.songs) { state.songs.associateBy { it.id } }
    val playlists = state.playlists.filter { matches(it.name, filter) }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (filter.isBlank()) item(key = "nueva") {
            Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { creating = true }.padding(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(.22f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Add, null, Modifier.size(46.dp))
                }
                Text("Nueva playlist", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 7.dp))
                Text("Crear", color = Color.White.copy(.58f), fontSize = 12.sp)
            }
        }
        items(playlists, key = { it.id }) { playlist ->
            val songs = playlist.songIds.mapNotNull(songsById::get)
            Box {
                Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface)
                    .combinedClickable(onClick = { openPlaylist(playlist) }, onLongClick = { menu = playlist }, onLongClickLabel = "Opciones de la playlist")
                    .padding(8.dp)) {
                    PlaylistCover(songs, Modifier.fillMaxWidth().aspectRatio(1f))
                    Text(playlist.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
                    Text(if (songs.isEmpty()) "Vacía" else "${songs.size} canciones · ${durationText(songs)}", color = Color.White.copy(.58f), fontSize = 12.sp, maxLines = 1)
                }
                DropdownMenu(menu?.id == playlist.id, { menu = null }, containerColor = MaterialTheme.colorScheme.surface.copy(.92f), shape = RoundedCornerShape(18.dp)) {
                    DropdownMenuItem(text = { Text("Reproducir") }, leadingIcon = { Icon(Icons.Default.PlayArrow, null) }, enabled = songs.isNotEmpty(),
                        onClick = { menu = null; vm.play(songs.first(), songs) })
                    DropdownMenuItem(text = { Text("Aleatorio") }, leadingIcon = { Icon(Icons.Default.Shuffle, null) }, enabled = songs.isNotEmpty(),
                        onClick = { menu = null; playShuffled(vm, songs) })
                    DropdownMenuItem(text = { Text("Renombrar") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = null; renaming = playlist })
                    DropdownMenuItem(text = { Text("Duplicar") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = { menu = null; vm.duplicatePlaylist(playlist.id) })
                    DropdownMenuItem(text = { Text("Eliminar") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = null; deleting = playlist })
                }
            }
        }
    }
    if (creating) PlaylistNameDialog("Nueva playlist", "", "Crear", { creating = false }) { name -> vm.createPlaylist(name.trim()); creating = false }
    renaming?.let { playlist ->
        PlaylistNameDialog("Renombrar playlist", playlist.name, "Guardar", { renaming = null }) { name -> vm.renamePlaylist(playlist.id, name); renaming = null }
    }
    deleting?.let { playlist ->
        AlertDialog(onDismissRequest = { deleting = null }, containerColor = MaterialTheme.colorScheme.surface.copy(.80f), shape = RoundedCornerShape(28.dp),
            title = { Text("Eliminar «${playlist.name}»") },
            text = { Text("Se borra la playlist; las canciones siguen en tu biblioteca.") },
            confirmButton = { TextButton({ vm.deletePlaylist(playlist.id); deleting = null }) { Text("Eliminar") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancelar") } })
    }
}

@Composable
private fun FavoritesSection(favorites: List<Song>, state: LibraryState, vm: LibraryViewModel) {
    if (favorites.isEmpty()) {
        EmptyLibraryMessage(Icons.Default.FavoriteBorder, "Sin favoritos todavía", "Toca el corazón de una canción, del teléfono o en línea, para guardarla aquí.")
        return
    }
    var order by rememberSaveable { mutableIntStateOf(0) }
    val sorted = remember(favorites, order) {
        when (order) {
            1 -> favorites.sortedBy { it.artist.lowercase() }
            2 -> favorites.sortedByDescending { (state.recent[it.id] ?: 0).toLong() }
            else -> favorites.sortedBy { it.title.lowercase() }
        }
    }
    val online = favorites.count { it.uri.scheme == "rmusic-online" }
    LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            ListActions("${favorites.size} canciones · ${durationText(favorites)}" + if (online > 0) " · $online en línea" else "", sorted, vm)
            SortChips(listOf("Título", "Artista", "Escuchadas"), order) { order = it }
        }
        items(sorted, key = { it.id }) { song -> SongRow(song, state, vm, sorted) }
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
    // One cover when the list has a single album; a mosaic of four different covers otherwise.
    val covers = remember(songs) { songs.distinctBy { it.album.lowercase() + it.artworkUri }.take(4) }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(.1f))) {
        when {
            songs.isEmpty() -> Icon(Icons.AutoMirrored.Filled.QueueMusic, null, Modifier.size(56.dp).align(Alignment.Center))
            covers.size < 4 -> Artwork(covers.first(), Modifier.fillMaxSize(), 0.dp, sizePx = 360)
            else -> Column { repeat(2) { row -> Row(Modifier.weight(1f)) { repeat(2) { col ->
                Artwork(covers[row * 2 + col], Modifier.weight(1f).fillMaxHeight(), 0.dp)
            } } } }
        }
    }
}

@Composable
private fun PlaylistNameDialog(title: String, initial: String, action: String, dismiss: () -> Unit, accept: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = MaterialTheme.colorScheme.surface.copy(.70f),
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title) },
        text = { OutlinedTextField(value, { value = it.take(80) }, singleLine = true, label = { Text("Nombre") }) },
        confirmButton = { TextButton({ accept(value) }, enabled = value.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(dismiss) { Text("Cancelar") } }
    )
}
