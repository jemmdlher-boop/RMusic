package com.rmusic.player.data

import android.content.Context
import android.util.AtomicFile
import com.rmusic.player.playback.OnlineQueue
import java.io.File
import java.security.KeyStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Online songs added to playlists. They have no file on the phone, so their metadata is kept here
 * to show and play them again. The file name is the one earlier versions used, so nothing is lost.
 */
internal class SavedOnlineSongs(private val context: Context) {
    private val file get() = File(context.filesDir, "account-songs.json")

    fun savedSongs(): List<Song> = runCatching {
        val array = JSONArray(file.readText())
        List(array.length()) { song(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    @Synchronized fun rememberSong(value: Song) {
        if (value.uri.scheme != "rmusic-online") return
        save((savedSongs() + value).distinctBy { it.id })
    }

    private fun save(songs: List<Song>) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(JSONArray().apply { songs.forEach { put(descriptor(it)) } }.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Exception) { atomic.failWrite(output); throw error }
    }

    private fun descriptor(song: Song): JSONObject {
        val raw = runCatching { JSONObject(song.uri.getQueryParameter("track").orEmpty()) }.getOrNull()
        val matchOnly = raw?.optBoolean("_rmusic_match_only") == true
        return JSONObject().put("source", if (!matchOnly) song.uri.getQueryParameter("source").orEmpty() else "")
            .put("id", if (matchOnly) "" else raw?.optString("id").orEmpty()).put("title", song.title).put("artist", song.artist)
            .put("album", song.album).put("durationMs", song.duration)
            .put("art", song.artworkUri.toString().takeIf { it.startsWith("https://") }.orEmpty())
    }

    private fun song(item: JSONObject): Song {
        val source = item.optString("source").ifBlank { com.rmusic.player.engine.MusicEngine.SOURCE }
        val track = JSONObject().put("id", item.optString("id").ifBlank {
            "match-" + (item.optString("title") + item.optString("artist")).hashCode()
        }).put("name", item.optString("title")).put("artists", item.optString("artist"))
            .put("album_name", item.optString("album")).put("duration_ms", item.optLong("durationMs"))
            .put("cover_url", item.optString("art"))
            .put("_rmusic_match_only", item.optString("id").isBlank())
        return OnlineQueue.song(source, track)
    }
}

/**
 * Google sign-in was removed. Earlier versions left the profile (name, e-mail, photo), the
 * encrypted cloud session and its key on the phone: this deletes them once.
 */
internal object LegacyAccountCleanup {
    private const val DONE = "google_account_removed"

    fun run(context: Context) {
        val app = context.applicationContext
        val onboarding = app.getSharedPreferences("rmusic_onboarding", Context.MODE_PRIVATE)
        if (onboarding.getBoolean(DONE, false)) return
        runCatching {
            listOf("rmusic_google_account", "rmusic_account_cloud", "account_playlist_owners").forEach { app.deleteSharedPreferences(it) }
            File(app.dataDir, "shared_prefs").listFiles()
                ?.filter { it.name.startsWith("account_library_") && it.name.endsWith(".xml") }
                ?.forEach { app.deleteSharedPreferences(it.name.removeSuffix(".xml")) }
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.let { store ->
                if (store.containsAlias("rmusic_cloud_session_v1")) store.deleteEntry("rmusic_cloud_session_v1")
            }
        }
        onboarding.edit().remove("google_welcome_completed").putBoolean(DONE, true).apply()
    }
}
