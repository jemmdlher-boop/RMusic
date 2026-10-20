package com.rmusic.player.data

import com.rmusic.player.connect.LocalConnectServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class RemotePlayback(
    val eventId: String,
    val origin: String,
    val track: JSONObject,
    val playing: Boolean,
    val positionMs: Long
)

/** Small shared-state client. Audio still uses the local extension engine; this
 * only keeps the user's library choices available on the other RMusic apps. */
object CloudSync {
    private val lock = Any()
    private var revision: Long? = null
    private var remote = JSONObject()
    private var lastPlaybackEvent: String? = null

    private fun connection(method: String): HttpURLConnection =
        (URL(LocalConnectServer.syncBase()).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
            if (method == "PUT") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }

    private fun read(connection: HttpURLConnection): JSONObject {
        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
        val result = JSONObject(stream.bufferedReader().use { it.readText() })
        if (connection.responseCode !in 200..299) throw CloudConflict(connection.responseCode, result)
        return result
    }

    fun pull(store: LocalStore, applyLocal: Boolean = true): Boolean = synchronized(lock) {
        runCatching {
            val request = connection("GET")
            val record = try { read(request) } finally { request.disconnect() }
            revision = record.optLong("revision", 0)
            remote = record.optJSONObject("state") ?: JSONObject()
            if (applyLocal && !store.usesAccountLibrary()) remote.optJSONObject("android")?.let { android ->
                val favorites = android.optJSONArray("favorites")?.longs()?.toSet()
                val playlists = android.optJSONArray("playlists")?.let(::playlists)
                val recent = android.optJSONObject("recent")?.longIntMap()
                if (favorites != null) store.saveFavorites(favorites)
                if (playlists != null) store.savePlaylists(playlists)
                if (recent != null) store.saveRecent(recent)
            }
            true
        }.getOrDefault(false)
    }

    fun push(store: LocalStore): Boolean = synchronized(lock) {
        // Signed-in libraries use authenticated account storage, not the shared LAN profile.
        if (store.usesAccountLibrary()) return true
        repeat(2) { attempt ->
            if (revision == null && !pull(store, applyLocal = false)) return false
            remote.put("android", JSONObject()
                .put("favorites", JSONArray(store.favorites().toList()))
                .put("playlists", playlistsJson(store.playlists()))
                .put("recent", JSONObject(store.recent().mapKeys { it.key.toString() }))
                .put("accountKey", store.syncAccountKey() ?: JSONObject.NULL)
                .put("updatedAt", System.currentTimeMillis()))
            val body = JSONObject().put("revision", revision).put("state", remote)
            try {
                val connection = connection("PUT")
                val saved = try {
                    connection.outputStream.bufferedWriter().use { it.write(body.toString()) }
                    read(connection)
                } finally { connection.disconnect() }
                revision = saved.optLong("revision", revision ?: 0)
                remote = saved.optJSONObject("state") ?: remote
                return true
            } catch (conflict: CloudConflict) {
                if (conflict.status != 409 || attempt == 1) return false
                revision = conflict.payload.optLong("revision", 0)
                remote = conflict.payload.optJSONObject("state") ?: JSONObject()
            } catch (_: Exception) { return false }
        }
        false
    }

    fun publishPlayback(store: LocalStore, song: Song, playing: Boolean, positionMs: Long): Boolean = synchronized(lock) {
        repeat(2) { attempt ->
            if (!pull(store, applyLocal = false)) return false
            val track = if (song.uri.scheme == "rmusic-online") {
                runCatching { JSONObject(song.uri.getQueryParameter("track").orEmpty()) }.getOrDefault(JSONObject()).apply {
                    put("source", song.uri.getQueryParameter("source").orEmpty())
                }
            } else JSONObject()
            track.put("id", track.optString("id", song.id.toString()))
                .put("name", song.title).put("title", song.title)
                .put("artists", song.artist).put("artist", song.artist).put("album_name", song.album)
                .put("duration_ms", song.duration).put("artwork", song.artworkUri.toString())
            val device = store.syncDeviceId()
            val eventId = "$device-${System.currentTimeMillis()}-${UUID.randomUUID()}"
            remote.put("playback", JSONObject().put("eventId", eventId).put("origin", device)
                .put("updatedAt", System.currentTimeMillis()).put("playing", playing)
                .put("positionMs", positionMs.coerceAtLeast(0L)).put("track", track))
            val body = JSONObject().put("revision", revision).put("state", remote)
            try {
                val request = connection("PUT")
                val saved = try {
                    request.outputStream.bufferedWriter().use { it.write(body.toString()) }
                    read(request)
                } finally { request.disconnect() }
                revision = saved.optLong("revision", revision ?: 0)
                remote = saved.optJSONObject("state") ?: remote
                lastPlaybackEvent = eventId
                return true
            } catch (conflict: CloudConflict) {
                if (conflict.status != 409 || attempt == 1) return false
                revision = conflict.payload.optLong("revision", 0)
                remote = conflict.payload.optJSONObject("state") ?: JSONObject()
            } catch (_: Exception) { return false }
        }
        false
    }

    fun pollPlayback(store: LocalStore): RemotePlayback? = synchronized(lock) {
        if (!pull(store, applyLocal = false)) return null
        val playback = remote.optJSONObject("playback") ?: return null
        val eventId = playback.optString("eventId")
        if (eventId.isBlank() || eventId == lastPlaybackEvent || playback.optString("origin") == store.syncDeviceId()) return null
        lastPlaybackEvent = eventId
        RemotePlayback(eventId, playback.optString("origin"), playback.optJSONObject("track") ?: return null,
            playback.optBoolean("playing", true), playback.optLong("positionMs", 0L))
    }

    private fun JSONArray.longs() = List(length()) { getLong(it) }
    private fun JSONObject.longIntMap() = keys().asSequence().associate { it.toLong() to getInt(it) }
    private fun playlists(value: JSONArray) = List(value.length()) { index ->
        value.getJSONObject(index).let { item -> Playlist(item.getLong("id"), item.getString("name"), item.getJSONArray("songs").longs()) }
    }
    private fun playlistsJson(items: List<Playlist>) = JSONArray().apply {
        items.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songIds))) }
    }
    private class CloudConflict(val status: Int, val payload: JSONObject) : Exception()
}
