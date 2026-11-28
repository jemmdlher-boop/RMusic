package com.rmusic.player.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class LocalStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("rmusic_store", Context.MODE_PRIVATE)
    fun syncDeviceId(): String = prefs.getString("sync_device_id", null) ?: "android-${UUID.randomUUID()}".also {
        prefs.edit().putString("sync_device_id", it).apply()
    }

    fun favorites(): Set<Long> = prefs.getStringSet("favorites", emptySet()).orEmpty().mapNotNull(String::toLongOrNull).toSet()
    fun saveFavorites(ids: Set<Long>) = prefs.edit().putStringSet("favorites", ids.map(Long::toString).toSet()).apply()
    fun manualSongOrder(): List<Long> = runCatching {
        val array = JSONArray(prefs.getString("manual_song_order", "[]"))
        List(array.length()) { array.getLong(it) }
    }.getOrDefault(emptyList())
    fun saveManualSongOrder(ids: List<Long>) = prefs.edit().putString("manual_song_order", JSONArray(ids).toString()).apply()
    fun sortMode(): SortMode = runCatching {
        SortMode.valueOf(prefs.getString("song_sort_mode", SortMode.TITLE.name)!!)
    }.getOrDefault(SortMode.TITLE)
    fun sortAscending(): Boolean = prefs.getBoolean("song_sort_ascending", true)
    fun saveSort(mode: SortMode, ascending: Boolean) = prefs.edit()
        .putString("song_sort_mode", mode.name).putBoolean("song_sort_ascending", ascending).apply()
    fun playCounts(): Map<Long, Int> = readLongIntMap("counts")
    fun recent(): Map<Long, Int> = readLongIntMap("recent")
    fun saveRecent(value: Map<Long, Int>) = writeLongIntMap("recent", value)
    @Synchronized fun increment(songId: Long) {
        val counts = playCounts().toMutableMap(); counts[songId] = (counts[songId] ?: 0) + 1; writeLongIntMap("counts", counts)
        val recents = recent().toMutableMap(); recents[songId] = (System.currentTimeMillis() / 1000L).toInt(); writeLongIntMap("recent", recents)
    }
    fun playlists(): List<Playlist> = runCatching {
        val array = JSONArray(prefs.getString("playlists", "[]"))
        List(array.length()) { i ->
            val item = array.getJSONObject(i); val songs = item.getJSONArray("songs")
            Playlist(item.getLong("id"), item.getString("name"), List(songs.length()) { songs.getLong(it) })
        }
    }.getOrDefault(emptyList())
    fun savePlaylists(items: List<Playlist>) {
        val array = JSONArray()
        items.forEach { list ->
            array.put(JSONObject().put("id", list.id).put("name", list.name).put("songs", JSONArray(list.songIds)))
        }
        prefs.edit().putString("playlists", array.toString()).apply()
    }
    private fun readLongIntMap(key: String): Map<Long, Int> = runCatching {
        val objectValue = JSONObject(prefs.getString(key, "{}")); objectValue.keys().asSequence().associate { it.toLong() to objectValue.getInt(it) }
    }.getOrDefault(emptyMap())
    private fun writeLongIntMap(key: String, value: Map<Long, Int>) {
        val json = JSONObject(); value.forEach { (id, count) -> json.put(id.toString(), count) }; prefs.edit().putString(key, json.toString()).apply()
    }
}
