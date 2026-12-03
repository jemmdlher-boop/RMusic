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
    val isRMusicDownload: Boolean = false,
    /** Track number from the file's tags (disc × 1000 + track), 0 when unknown. */
    val track: Int = 0,
    /** Size of the file on the phone in bytes, 0 for online songs. */
    val size: Long = 0L
)

data class Playlist(val id: Long, val name: String, val songIds: List<Long>)
data class AlbumGroup(val name: String, val artist: String, val songs: List<Song>)
enum class SortMode(val label: String) {
    MANUAL("Manual"), TITLE("Título"), ARTIST("Artista"), ALBUM("Álbum"), GENRE("Género"),
    ADDED("Agregadas recientemente"), MOST_PLAYED("Más escuchadas"), RECENT("Escuchadas recientemente")
}
