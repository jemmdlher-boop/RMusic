package com.rmusic.player.data

import com.rmusic.player.engine.NetworkMonitor
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL

data class LyricWord(val text: String, val startMs: Long, val endMs: Long)
data class LyricLine(val timeMs: Long, val text: String, val words: List<LyricWord> = emptyList())
data class Lyrics(val plain: String = "", val lines: List<LyricLine> = emptyList(), val message: String = "", val source: String = "",
    /** LRCLIB did not answer, so it is not known whether the song has lyrics: they are looked for again. */
    val unreachable: Boolean = false)

object LyricsRepository {
    private fun request(endpoint: String, params: Map<String, String>): String? {
        val query = params.entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val connection = (URL("https://lrclib.net/api/$endpoint?$query").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000; readTimeout = 6000
            setRequestProperty("User-Agent", "RMusic/1.0")
        }
        return try {
            val code = connection.responseCode
            NetworkMonitor.answered()
            if (code in 200..299) connection.inputStream.bufferedReader().use { it.readText() } else null
        } finally { connection.disconnect() }
    }

    private fun text(json: JSONObject, key: String): String = if (json.isNull(key)) "" else json.optString(key, "")
    private fun decode(json: JSONObject) = Lyrics(text(json, "plainLyrics"), parse(text(json, "syncedLyrics")), source = "LRCLIB")
    private fun normalized(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")

    /** Like [find], and once more if the connection came back while an attempt was failing. */
    fun findOnline(song: Song): Lyrics {
        while (true) {
            val network = NetworkMonitor.restored.value
            val found = find(song)
            if (!found.unreachable || NetworkMonitor.restored.value == network) return found
        }
    }

    private fun find(song: Song): Lyrics {
        var unreachable = false
        val exact = runCatching {
            request("get", mapOf("track_name" to song.title, "artist_name" to song.artist,
                "album_name" to song.album, "duration" to (song.duration / 1000).toString()))?.let { decode(JSONObject(it)) }
        }.onFailure { if (it is IOException) unreachable = true }.getOrNull()
        if (exact?.lines?.isNotEmpty() == true) return exact
        val synced = runCatching {
            val source = request("search", mapOf("track_name" to song.title, "artist_name" to song.artist)) ?: return@runCatching null
            val results = org.json.JSONArray(source)
            (0 until results.length()).map { results.getJSONObject(it) }
                .filter { normalized(text(it, "trackName")) == normalized(song.title) &&
                    normalized(text(it, "artistName")) == normalized(song.artist) &&
                    song.duration > 0 && kotlin.math.abs(it.optDouble("duration", -1000.0) - song.duration / 1000.0) <= 3.0 }
                .sortedBy { kotlin.math.abs(it.optDouble("duration") - song.duration / 1000.0) }
                .map(::decode).firstOrNull { it.lines.isNotEmpty() }
        }.onFailure { if (it is IOException) unreachable = true }.getOrNull()
        return synced ?: exact?.takeIf { it.plain.isNotBlank() } ?: when {
            !unreachable -> Lyrics(message = "Letra no disponible")
            NetworkMonitor.connected -> Lyrics(message = "El servicio de letras no responde. Se intentará más tarde.", unreachable = true)
            NetworkMonitor.offline -> Lyrics(message = "Sin conexión. La letra se buscará cuando vuelva.", unreachable = true)
            else -> Lyrics(message = "La red todavía no responde. La letra se buscará en cuanto lo haga.", unreachable = true)
        }.also { if (unreachable) NetworkMonitor.unanswered() }
    }

    internal fun parse(value: String): List<LyricLine> = value.lineSequence().mapNotNull { line ->
        val match = Regex("\\[(\\d+):(\\d+)(?:\\.(\\d+))?]\\s*(.*)").find(line) ?: return@mapNotNull null
        val min = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val sec = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
        val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        LyricLine((min * 60 + sec) * 1000 + fraction, match.groupValues[4])
    }.filter { it.text.isNotBlank() }.toList()
}
