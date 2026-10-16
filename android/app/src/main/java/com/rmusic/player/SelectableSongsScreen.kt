package com.rmusic.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rmusic.player.data.Song

@Composable
internal fun SelectableSongsScreen(state: LibraryState, vm: LibraryViewModel, delete: (List<Song>) -> Unit) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var confirmation by remember { mutableStateOf<List<Song>?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    val songs = sortedSongs(state, query)
    LaunchedEffect(state.songs) { selected = selected.intersect(state.songs.map { it.id }.toSet()) }
    fun toggle(song: Song) { selected = if (song.id in selected) selected - song.id else selected + song.id }
    BackHandler(selected.isNotEmpty()) { selected = emptySet() }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (selected.isEmpty()) "Canciones" else "${selected.size} seleccionadas",
                Modifier.weight(1f), fontSize = if (selected.isEmpty()) 34.sp else 22.sp, fontWeight = FontWeight.Bold)
            if (selected.isNotEmpty()) {
                IconButton({ selected = emptySet() }) { Icon(Icons.Default.Close, "Cancelar selección") }
                IconButton({ confirmation = state.songs.filter { it.id in selected } }) { Icon(Icons.Default.Delete, "Eliminar seleccionadas") }
            } else Box {
                IconButton({ sortMenu = true }) { Icon(Icons.Default.Sort, "Ordenar") }
                DropdownMenu(sortMenu, { sortMenu = false }, shape = RoundedCornerShape(22.dp)) {
                    com.rmusic.player.data.SortMode.entries.filter { it.name in setOf("MANUAL", "TITLE", "ALBUM", "RECENT") }.forEach { mode ->
                        DropdownMenuItem(text = { Text(mode.label) }, onClick = { vm.setSort(mode); sortMenu = false })
                    }
                }
            }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("Buscar canción") }, leadingIcon = { Icon(Icons.Default.Search, null) },
            shape = RoundedCornerShape(28.dp))
        if (selected.isNotEmpty()) TextButton({ selected = selected + songs.map { it.id } }) { Text("Seleccionar todas las visibles") }
        else Text("Títulos", Modifier.padding(vertical = 14.dp), fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        if (state.sort == com.rmusic.player.data.SortMode.MANUAL && query.isNotBlank() && selected.isEmpty())
            Text("Borra la búsqueda para cambiar el orden manual.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                SongRow(song, state, vm, songs,
                    selected = if (selected.isEmpty()) null else song.id in selected,
                    select = { toggle(song) }, delete = { toggle(song) },
                    manualOrder = state.sort == com.rmusic.player.data.SortMode.MANUAL && query.isBlank() && selected.isEmpty(),
                    moveUp = if (index > 0) ({ vm.moveSong(song.id, -1) }) else null,
                    moveDown = if (index < songs.lastIndex) ({ vm.moveSong(song.id, 1) }) else null)
            }
        }
    }
    confirmation?.let { targets ->
        AlertDialog(onDismissRequest = { confirmation = null }, shape = RoundedCornerShape(28.dp),
            title = { Text("Eliminar ${targets.size} canciones") },
            text = { Text("Se borrarán permanentemente del dispositivo las canciones seleccionadas.") },
            confirmButton = { TextButton({
                confirmation = null
                selected = emptySet()
                delete(targets)
            }) { Text("Eliminar") } },
            dismissButton = { TextButton({ confirmation = null }) { Text("Cancelar") } })
    }
}
