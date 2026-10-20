package com.rmusic.player.data

import android.content.Context
import android.util.AtomicFile
import com.rmusic.player.ExtensionRuntime
import com.rmusic.player.playback.OnlineQueue
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Portable metadata only: file paths, content URIs and audio are never uploaded. */
internal class AccountLibrary(private val context: Context, private val store: LocalStore) {
    private fun prefs() = context.getSharedPreferences("account_library_" + store.syncAccountKey(), Context.MODE_PRIVATE)
    private fun owners() = context.getSharedPreferences("account_playlist_owners", Context.MODE_PRIVATE)
    private fun cached(): JSONObject = runCatching { JSONObject(prefs().getString("baseline", "{}")) }.getOrDefault(JSONObject())
    private fun saveSongs(songs: List<Song>) {
        val file = AtomicFile(File(context.filesDir, "account-songs.json"))
        val output = file.startWrite()
        try {
            val text = JSONArray().apply { songs.forEach { put(descriptor(it)) } }.toString()
            output.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) { file.failWrite(output); throw error }
    }
    fun savedSongs(): List<Song> = runCatching {
        val array = JSONArray(File(context.filesDir, "account-songs.json").readText())
        List(array.length()) { song(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    @Synchronized fun rememberSong(value: Song) {
        if (value.uri.scheme != "rmusic-online") return
        val songs = (savedSongs() + value).distinctBy { it.id }
        saveSongs(songs)
    }
    private fun descriptor(song: Song): JSONObject {
        val online = song.uri.scheme == "rmusic-online"
        val raw = if (online) runCatching { JSONObject(song.uri.getQueryParameter("track").orEmpty()) }.getOrNull() else null
        val matchOnly = raw?.optBoolean("_rmusic_match_only") == true
        return JSONObject().put("source", if (online && !matchOnly) song.uri.getQueryParameter("source").orEmpty() else "")
            .put("id", if (matchOnly) "" else raw?.optString("id").orEmpty()).put("title", song.title).put("artist", song.artist)
            .put("album", song.album).put("durationMs", song.duration)
            .put("art", song.artworkUri.toString().takeIf { it.startsWith("https://") }.orEmpty())
    }
    private fun song(item: JSONObject): Song {
        val source = item.optString("source").ifBlank { ExtensionRuntime.DEFAULT_PROVIDER }
        val track = JSONObject().put("id", item.optString("id").ifBlank {
            "match-" + (item.optString("title") + item.optString("artist")).hashCode()
        }).put("name", item.optString("title")).put("artists", item.optString("artist"))
            .put("album_name", item.optString("album")).put("duration_ms", item.optLong("durationMs"))
            .put("cover_url", item.optString("art"))
            .put("_rmusic_match_only", item.optString("id").isBlank())
        return OnlineQueue.song(source, track)
    }
    private fun content(name: String, tracks: JSONArray, deleted: Boolean = false) = JSONObject()
        .put("name", name).put("tracks", tracks).put("deleted", deleted)
    private fun content(item: JSONObject) = content(item.optString("name"), item.optJSONArray("tracks") ?: JSONArray(), item.optBoolean("deleted"))
    data class Incoming(val record: JSONObject, val songs: List<Song>, val playlists: List<Playlist>, val mapping: JSONObject, val account: String)
    fun exchange(songs: List<Song>, playlists: List<Playlist>): Incoming {
        val account = store.syncAccountKey() ?: error("Inicia sesión con Google.")
        val baseline = cached()
        val old = baseline.optJSONObject("entries") ?: JSONObject()
        val mapping = baseline.optJSONObject("mapping") ?: JSONObject()
        val local = JSONObject()
        val knownSongs = (songs + savedSongs()).associateBy { it.id }
        for (playlist in playlists) {
            val localId = playlist.id.toString()
            val owner = owners().getString(localId, null)
            if (owner != null && owner != account) continue
            val id = mapping.optString(localId).ifBlank { "${store.syncDeviceId()}-$localId" }.also { mapping.put(localId, it) }
            val tracks = JSONArray()
            for (songId in playlist.songIds) knownSongs[songId]?.let { tracks.put(descriptor(it)) }
            // A missing MediaStore scan must never silently erase playlist entries.
            if (tracks.length() != playlist.songIds.size) continue
            local.put(id, content(playlist.name, tracks))
        }
        val changes = JSONArray()
        for (id in local.keys()) {
            val value = local.getJSONObject(id)
            val previous = old.optJSONObject(id)
            if (previous == null || content(previous).toString() != value.toString()) changes.put(JSONObject(value.toString())
                .put("id", id).put("version", previous?.optInt("version") ?: 0).put("editId",
                    UUID.nameUUIDFromBytes((id + ":" + (previous?.optInt("version") ?: 0) + ":" + value).toByteArray()).toString()))
        }
        val existingLocalIds = playlists.map { it.id.toString() }.toSet()
        for (localId in mapping.keys()) {
            val id = mapping.getString(localId)
            val previous = old.optJSONObject(id)
            if (localId !in existingLocalIds && previous != null && !previous.optBoolean("deleted")) {
                changes.put(content(previous.optString("name"), JSONArray(), true).put("id", id)
                    .put("version", previous.optInt("version")).put("editId", "delete-$id-${previous.optInt("version")}"))
            }
        }
        val response = if (changes.length() == 0) AccountCloud.request(context, "library", expectedAccount = account)
            else AccountCloud.request(context, "library", "PUT", JSONObject().put("changes", changes), expectedAccount = account)
        check(store.syncAccountKey() == account) { "La cuenta cambió; se canceló esta sincronización." }
        val entries = response.optJSONObject("state")?.optJSONArray("playlists") ?: JSONArray()
        val outputSongs = knownSongs.values.toMutableList()
        val outputLists = playlists.toMutableList()
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i); val id = entry.getString("id")
            val localId = mapping.keys().asSequence().firstOrNull { mapping.optString(it) == id }?.toLongOrNull()
                ?: (-1L - (id.hashCode().toLong() and 0xffffffffL)).also { mapping.put(it.toString(), id) }
            outputLists.removeAll { it.id == localId }
            if (entry.optBoolean("deleted")) continue
            val tracks = entry.optJSONArray("tracks") ?: JSONArray()
            val ids = List(tracks.length()) { index ->
                val item = tracks.getJSONObject(index)
                val found = outputSongs.firstOrNull { it.uri.scheme != "rmusic-online" &&
                    it.title.equals(item.optString("title"), true) && it.artist.equals(item.optString("artist"), true) }
                    ?: song(item).also { result -> if (outputSongs.none { it.id == result.id }) outputSongs.add(result) }
                found.id
            }
            outputLists.add(Playlist(localId, entry.optString("name"), ids))
        }
        return Incoming(response, outputSongs, outputLists, mapping, account)
    }
    @Synchronized fun accept(incoming: Incoming) {
        check(store.syncAccountKey() == incoming.account) { "La cuenta cambió; sincronización cancelada." }
        val entries = incoming.record.optJSONObject("state")?.optJSONArray("playlists") ?: JSONArray()
        val map = JSONObject(); for (i in 0 until entries.length()) entries.getJSONObject(i).let { map.put(it.getString("id"), it) }
        context.getSharedPreferences("account_library_" + incoming.account, Context.MODE_PRIVATE).edit()
            .putString("baseline", JSONObject().put("entries", map).put("mapping", incoming.mapping).toString()).commit()
        val ownerEdit = owners().edit()
        for (localId in incoming.mapping.keys()) ownerEdit.putString(localId, incoming.account)
        ownerEdit.commit()
        saveSongs((savedSongs() + incoming.songs.filter { it.uri.scheme == "rmusic-online" }).distinctBy { it.id })
    }
}
