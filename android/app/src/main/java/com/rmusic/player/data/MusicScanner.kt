package com.rmusic.player.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore

object MusicScanner {
    fun scan(context: Context): List<Song> {
        val columns = mutableListOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.SIZE
        )
        columns += if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            MediaStore.Audio.Media.DATA
        }
        val result = mutableListOf<Song>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            columns.toTypedArray(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                "${MediaStore.Audio.Media.IS_MUSIC}=1 AND (${MediaStore.Audio.Media.DURATION}>30000 OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE 'Music/RMusic/%')"
            else "${MediaStore.Audio.Media.IS_MUSIC}=1 AND (${MediaStore.Audio.Media.DURATION}>30000 OR ${MediaStore.Audio.Media.DATA} LIKE '%/Music/RMusic/%')",
            null,
            "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durationIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val dateIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val trackIndex = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val sizeIndex = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.RELATIVE_PATH
            } else {
                MediaStore.Audio.Media.DATA
            }
            val pathIndex = cursor.getColumnIndex(pathColumn)
            while (cursor.moveToNext()) {
                val path = if (pathIndex >= 0) cursor.getString(pathIndex).orEmpty() else ""
                val album = cursor.getString(albumIndex).orEmpty()
                if (path.contains("WhatsApp", true) || album.contains("WhatsApp", true)) continue
                val id = cursor.getLong(idIndex)
                result += Song(
                    id = id,
                    title = cursor.getString(titleIndex).orEmpty().ifBlank { "Sin titulo" },
                    artist = cursor.getString(artistIndex).orEmpty().takeUnless { it == "<unknown>" }.orEmpty().ifBlank { "Artista desconocido" },
                    album = album.takeUnless { it == "<unknown>" }.orEmpty().ifBlank { "Sin album" },
                    duration = cursor.getLong(durationIndex),
                    dateAdded = cursor.getLong(dateIndex),
                    uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                    artworkUri = com.rmusic.player.DownloadArtwork.cached(context,
                        cursor.getString(titleIndex).orEmpty(), cursor.getString(artistIndex).orEmpty(), album)
                        ?: ContentUris.withAppendedId(android.net.Uri.parse("content://media/external/audio/albumart"), cursor.getLong(albumIdIndex)),
                    isRMusicDownload = path.contains("Music/RMusic/", ignoreCase = true),
                    track = if (trackIndex >= 0) cursor.getInt(trackIndex) else 0,
                    size = if (sizeIndex >= 0) cursor.getLong(sizeIndex) else 0L
                )
            }
        }
        return result
    }
}
