package com.rmusic.player

import org.json.JSONArray
import org.json.JSONObject

internal object DownloadSearch {
    fun kind(item: JSONObject): String = canonical(item.optString("item_type", "track"))
    fun canonical(value: String) = when (value.lowercase()) {
        "artists", "artist" -> "artist"
        "albums", "album" -> "album"
        "playlists", "playlist" -> "playlist"
        else -> "track"
    }
    fun categories(provider: JSONObject?): List<Pair<String, String>> {
        val filters = provider?.optJSONObject("search_behavior")?.optJSONArray("filters") ?: JSONArray()
        return listOf("all" to "Todo") + (0 until filters.length()).map {
            val id = filters.getJSONObject(it).getString("id")
            id to label(canonical(id))
        }.distinctBy { canonical(it.first) }
    }
    fun label(kind: String) = when (kind) { "artist" -> "Artistas"; "album" -> "Álbumes"; "playlist" -> "Playlists"; else -> "Canciones" }
    fun options(provider: JSONObject, category: String): String {
        require(categories(provider).any { it.first == category })
        return JSONObject().put("limit", 30).apply { if (category != "all") put("filter", category) }.toString()
    }
    fun items(array: JSONArray): List<JSONObject> = (0 until array.length()).map { array.getJSONObject(it) }
        .filter { it.optString("id").isNotBlank() }.distinctBy { kind(it) + ":" + it.getString("id") }
    fun detailItems(result: JSONObject): List<JSONObject> {
        val all = JSONArray()
        for ((key, kind) in listOf("albums" to "album", "releases" to "album", "top_tracks" to "track", "track_list" to "track", "tracks" to "track")) {
            val values = result.optJSONArray(key) ?: continue
            for (i in 0 until values.length()) all.put(JSONObject(values.getJSONObject(i).toString()).put("item_type", kind))
        }
        return items(all)
    }
}
