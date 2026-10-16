package com.rmusic.player.data

import android.net.Uri

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String = "",
    val duration: Long,
    val dateAdded: Long,
    val uri: Uri,
    val artworkUri: Uri,
    /** True only for files written by RMusic to its own download folder. */
    val isRMusicDownload: Boolean = false
)

data class Playlist(val id: Long, val name: String, val songIds: List<Long>)
data class AlbumGroup(val name: String, val artist: String, val songs: List<Song>)
enum class SortMode(val label: String) {
    MANUAL("Manual"), TITLE("Titulo"), ARTIST("Artista"), ALBUM("Album"), GENRE("Genero"),
    ADDED("Agregadas recientemente"), MOST_PLAYED("Mas escuchadas"), RECENT("Escuchadas recientemente")
}
