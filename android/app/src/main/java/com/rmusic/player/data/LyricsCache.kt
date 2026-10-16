package com.rmusic.player.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LyricsCache(context: Context) {
    private val directory = File(context.filesDir, "lyrics").apply { mkdirs() }

    fun load(songId: Long): Lyrics? = runCatching {
        val source = file(songId)
        if (!source.isFile) return null
        val json = JSONObject(source.readText())
        val array = json.optJSONArray("lines") ?: JSONArray()
        val lines = List(array.length()) { index ->
            val line = array.getJSONObject(index)
            val wordArray = line.optJSONArray("words") ?: JSONArray()
            val words = List(wordArray.length()) { wordIndex ->
                val word = wordArray.getJSONObject(wordIndex)
                LyricWord(word.getString("text"), word.getLong("startMs"), word.getLong("endMs"))
            }
            LyricLine(line.getLong("timeMs"), line.getString("text"), words)
        }
        // Older cached lyrics were downloaded exclusively from LRCLIB.
        Lyrics(plain = json.optString("plain"), lines = lines, source = json.optString("source", "LRCLIB"))
    }.getOrNull()

    fun save(songId: Long, lyrics: Lyrics): Boolean = runCatching {
        if (lyrics.plain.isBlank() && lyrics.lines.isEmpty()) return false
        val lines = JSONArray()
        lyrics.lines.forEach { line ->
            val words = JSONArray()
            line.words.forEach { word ->
                words.put(JSONObject().put("text", word.text).put("startMs", word.startMs).put("endMs", word.endMs))
            }
            lines.put(JSONObject().put("timeMs", line.timeMs).put("text", line.text).put("words", words))
        }
        file(songId).writeText(JSONObject().put("plain", lyrics.plain).put("lines", lines).put("source", lyrics.source).toString())
        true
    }.getOrDefault(false)

    private fun file(songId: Long) = File(directory, "$songId.json")
}
