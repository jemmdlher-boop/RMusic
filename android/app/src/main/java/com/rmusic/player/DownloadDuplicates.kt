package com.rmusic.player

import android.content.Context
import com.rmusic.player.data.MusicScanner
import com.rmusic.player.data.Song
import com.rmusic.player.data.AlbumGroup
import com.rmusic.player.data.Playlist
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

internal object DownloadDuplicates {
    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun library(context: Context): List<Song> =
        try { MusicScanner.scan(context) } catch (_: SecurityException) { emptyList() }

    // Index of the library by title and artist, rebuilt only when the library list changes. Every
    // online play checks the library first, so this keeps that check off the start time.
    @Volatile private var libraryIndex: Pair<List<Song>, Map<String, List<Song>>>? = null

    private fun index(songs: List<Song>): Map<String, List<Song>> {
        libraryIndex?.let { (list, map) -> if (list === songs) return map }
        return songs.groupBy { localKey(it.title, it.artist) }.also { libraryIndex = songs to it }
    }

    fun localSong(track: JSONObject, songs: List<Song>): Song? {
        return findLocal(track, index(songs))
    }

    /**
     * Resolves a collection in one indexed pass. A playlist may contain dozens
     * of tracks, so calling [localSong] for every row used to repeatedly scan
     * the entire library when the user changed tracks.
     */
    fun localQueue(tracks: List<JSONObject>, songs: List<Song>): List<Song?> {
        val byTitleAndArtist = index(songs)
        return tracks.map { track -> findLocal(track, byTitleAndArtist) }
    }

    private fun findLocal(track: JSONObject, byTitleAndArtist: Map<String, List<Song>>): Song? {
        val title = normalize(track.optString("name"))
        val artist = normalize(track.optString("artists"))
        if (title.isBlank() || artist.isBlank()) return null
        val album = normalize(track.optString("album_name"))
        val duration = track.optLong("duration_ms")
        val candidates = byTitleAndArtist["$title\u0000$artist"].orEmpty()
        if (duration > 0 && candidates.any { it.duration > 0 }) return candidates.firstOrNull {
            it.duration > 0 && kotlin.math.abs(duration - it.duration) <= 2_000L
        }
        if (album.isNotBlank()) return candidates.firstOrNull { normalize(it.album) == album }
        return candidates.singleOrNull()
    }

    private fun localKey(title: String, artist: String) = "${normalize(title)}\u0000${normalize(artist)}"

    fun localAlbum(item: JSONObject, songs: List<Song>): AlbumGroup? {
        val title = normalize(item.optString("name"))
        val artist = normalize(item.optString("artists"))
        if (title.isBlank()) return null
        val matching = songs.filter { normalize(it.album) == title }
        if (matching.isEmpty() || (artist.isNotBlank() && matching.none { normalize(it.artist) == artist })) return null
        if (artist.isBlank() && matching.map { normalize(it.artist) }.distinct().size > 1) return null
        val totalTracks = item.optInt("total_tracks")
        if (totalTracks > 0 && matching.size < totalTracks) return null
        return AlbumGroup(matching.first().album, matching.first().artist, matching)
    }

    fun localPlaylist(item: JSONObject, playlists: List<Playlist>): Playlist? {
        val name = normalize(item.optString("name"))
        val totalTracks = item.optInt("total_tracks")
        return if (name.isBlank()) null else playlists.firstOrNull {
            normalize(it.name) == name && it.songIds.isNotEmpty() && (totalTracks <= 0 || it.songIds.size >= totalTracks)
        }
    }

    fun exists(context: Context, track: JSONObject, songs: List<Song>): Boolean {
        val title = normalize(track.optString("name"))
        val artist = normalize(track.optString("artists"))
        if (title.isBlank() || artist.isBlank()) return false
        val album = normalize(track.optString("album_name"))
        val duration = track.optLong("duration_ms")
        return songs.any { song ->
            val metadataMatches = normalize(song.title) == title && normalize(song.artist) == artist &&
                (if (duration > 0 && song.duration > 0) kotlin.math.abs(duration - song.duration) <= 2_000L
                else album.isNotBlank() && normalize(song.album) == album)
            metadataMatches && runCatching {
                context.contentResolver.openAssetFileDescriptor(song.uri, "r")?.use { it.length != 0L } == true
            }.getOrDefault(false)
        }
    }

    // The same request from another provider or quality still belongs to one job.
    fun key(track: JSONObject): String {
        val identity = listOf("name", "artists", "album_name").joinToString("|") { normalize(track.optString(it)) }
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
