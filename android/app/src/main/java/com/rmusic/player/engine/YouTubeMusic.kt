package com.rmusic.player.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.IOException

/**
 * Finds the YouTube Music recording of a Spotify song and resolves a direct audio link for it.
 *
 * Links must accept byte ranges anywhere in the file, because playback and seeking read the song
 * in blocks. Checked against googlevideo (2026-11): ANDROID_VR, IOS and the audio formats of
 * ANDROID serve only the first megabyte and refuse every later range with 403. VISIONOS serves
 * opus/AAC audio without a PO token or player challenges, and the muxed itag 18 of ANDROID serves
 * every range too, so those are the two candidates, in that order.
 */
internal object YouTubeMusic {
    private const val TAG = "RMusicYouTube"
    private const val PREFS = "rmusic_engine"
    private const val VISITOR_KEY = "yt_visitor"
    private const val VISITOR_TTL_MS = 3L * 24 * 60 * 60 * 1000
    private const val MATCH_PREFS = "rmusic_yt_matches"
    private const val MATCH_TTL_MS = 30L * 24 * 60 * 60 * 1000
    private const val MAX_MATCHES = 600
    private const val MUSIC_VERSION = "1.20240801.01.00"
    private const val SONGS_FILTER = "EgWKAQIIAQ=="
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")

    /** One InnerTube player client and the formats of it that are known to stream fully. */
    class Client(val name: String, val headerName: String, val version: String, val userAgent: String,
                 val context: JSONObject, val itags: List<Int>)

    private val VISIONOS = Client("visionos", "101", "0.1",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
        JSONObject().put("clientName", "VISIONOS").put("clientVersion", "0.1").put("osName", "visionOS")
            .put("osVersion", "1.3.21O771").put("deviceMake", "Apple").put("deviceModel", "RealityDevice14,1"),
        listOf(251, 140, 250, 249, 139))
    private val ANDROID = Client("android", "3", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip",
        JSONObject().put("clientName", "ANDROID").put("clientVersion", "20.10.38").put("osName", "Android").put("osVersion", "11"),
        listOf(18))
    val clients = listOf(VISIONOS, ANDROID)
    private const val MAX_VIDEO_LINES = 1080
    /** The client that also serves video-only MP4 (H.264) that accepts byte ranges. */
    val videoClient: Client get() = VISIONOS

    class Link(val videoId: String, val client: String, val url: String, val userAgent: String,
               val itag: Int, val mimeType: String, val contentLength: Long) {
        val extension: String get() = when {
            mimeType.contains("webm") -> "opus"
            itag == 18 || mimeType.startsWith("video/mp4") -> "mp4"
            else -> "m4a"
        }
        val headers: Map<String, String> get() = mapOf("User-Agent" to userAgent)
    }

    class Row(val videoId: String, val title: String, val artists: String, val durationMs: Long)

    // ---------------------------------------------------------------- visitor id

    private val visitorLock = Any()
    @Volatile private var visitor: String = ""
    @Volatile private var visitorAt: Long = 0L

    private fun visitorData(context: Context, refresh: Boolean = false): String = synchronized(visitorLock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!refresh) {
            if (visitor.isEmpty()) {
                visitor = prefs.getString(VISITOR_KEY, "").orEmpty()
                visitorAt = prefs.getLong("${VISITOR_KEY}_at", 0L)
            }
            if (visitor.isNotEmpty() && System.currentTimeMillis() - visitorAt < VISITOR_TTL_MS) return visitor
        }
        val response = EngineHttp.post("https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
            JSONObject().put("context", musicContext()).toString(), musicHeaders())
        val value = if (response.ok) Uri.decode(JSONObject(response.body).str("responseContext", "visitorData")) else ""
        if (value.isBlank()) throw IOException("YouTube no entregó un identificador de visitante (HTTP ${response.code})")
        remember(context, value)
        value
    }

    private fun remember(context: Context, value: String) {
        visitor = value; visitorAt = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(VISITOR_KEY, value).putLong("${VISITOR_KEY}_at", visitorAt).apply()
    }

    private fun musicContext() = JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX")
        .put("clientVersion", MUSIC_VERSION).put("hl", "en").put("gl", "US"))

    private fun musicHeaders() = mapOf("Content-Type" to "application/json", "User-Agent" to EngineHttp.BROWSER_UA,
        "Origin" to "https://music.youtube.com", "X-YouTube-Client-Name" to "67", "X-YouTube-Client-Version" to MUSIC_VERSION)

    // ---------------------------------------------------------------- search and matching

    fun search(context: Context, query: String): List<Row> {
        val response = EngineHttp.post("https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
            JSONObject().put("context", musicContext()).put("query", query).put("params", SONGS_FILTER).toString(), musicHeaders())
        if (!response.ok) throw IOException("YouTube Music no respondió a la búsqueda (HTTP ${response.code})")
        val data = JSONObject(response.body)
        // The search also hands out a visitor id: the first song then needs no extra request.
        if (visitor.isEmpty()) Uri.decode(data.str("responseContext", "visitorData")).takeIf { it.isNotBlank() }?.let { remember(context, it) }
        return data.collect("musicResponsiveListItemRenderer").mapNotNull(::row)
    }

    private fun row(item: JSONObject): Row? {
        val videoId = item.str("playlistItemData", "videoId").ifBlank {
            item.str("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId")
        }
        if (!VIDEO_ID.matches(videoId)) return null
        val columns = item.arr("flexColumns").objects().map { it.arr("musicResponsiveListItemFlexColumnRenderer", "text", "runs").objects() }
        val title = columns.getOrNull(0).orEmpty().joinToString("") { it.optString("text") }
        val details = columns.getOrNull(1).orEmpty()
        val linked = details.filter { it.str("navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs",
            "browseEndpointContextMusicConfig", "pageType") == "MUSIC_PAGE_TYPE_ARTIST" }.map { it.optString("text") }
        val artists = linked.ifEmpty { listOf(details.firstOrNull()?.optString("text").orEmpty()) }.joinToString(", ")
        val duration = details.map { it.optString("text").trim() }.lastOrNull { it.matches(Regex("\\d+(:\\d{2}){1,2}")) }
            ?.split(':')?.fold(0L) { total, part -> total * 60 + part.toLong() }?.times(1000L) ?: 0L
        return if (title.isBlank()) null else Row(videoId, title, artists, duration)
    }

    private fun words(text: String) = SpotifyWeb.normalize(text).split(' ').filter { it.isNotEmpty() }

    /** Share of the words of [a] that also appear in [b]. */
    private fun overlap(a: String, b: String): Double {
        val source = words(a)
        if (source.isEmpty()) return 0.0
        val target = words(b).toSet()
        return source.count { it in target }.toDouble() / source.size
    }

    /** Up to three recordings with the same title, artist and length, best first. */
    fun matches(title: String, artists: String, durationMs: Long, rows: List<Row>): List<String> {
        val tolerance = maxOf(15_000L, (durationMs * 0.08).toLong())
        fun score(row: Row) = overlap(title, row.title) * 3 + overlap(artists, row.artists) -
            minOf(1.0, kotlin.math.abs((if (row.durationMs > 0) row.durationMs else durationMs) - durationMs) / 15_000.0)
        return rows.filter { row ->
            overlap(title, row.title) >= 0.7 && overlap(artists, row.artists) >= 0.5 &&
                (row.durationMs <= 0 || durationMs <= 0 || kotlin.math.abs(row.durationMs - durationMs) < tolerance)
        }.sortedByDescending(::score).map { it.videoId }.distinct().take(3)
    }

    fun savedMatch(context: Context, spotifyId: String): List<String> {
        val raw = context.getSharedPreferences(MATCH_PREFS, Context.MODE_PRIVATE).getString(spotifyId, null) ?: return emptyList()
        val (videos, time) = raw.split('|').let { it.getOrElse(0) { "" } to (it.getOrNull(1)?.toLongOrNull() ?: 0L) }
        if (System.currentTimeMillis() - time > MATCH_TTL_MS) return emptyList()
        return videos.split(',').filter { VIDEO_ID.matches(it) }
    }

    fun rememberMatch(context: Context, spotifyId: String, videos: List<String>) {
        if (spotifyId.isBlank() || videos.isEmpty()) return
        val prefs = context.getSharedPreferences(MATCH_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit().putString(spotifyId, videos.take(3).joinToString(",") + "|" + System.currentTimeMillis())
        val all = prefs.all
        if (all.size > MAX_MATCHES) {
            all.entries.sortedBy { (it.value as? String)?.substringAfter('|')?.toLongOrNull() ?: 0L }
                .take(all.size - MAX_MATCHES + 50).forEach { editor.remove(it.key) }
        }
        editor.apply()
    }

    fun forgetMatch(context: Context, spotifyId: String) {
        context.getSharedPreferences(MATCH_PREFS, Context.MODE_PRIVATE).edit().remove(spotifyId).apply()
    }

    // ---------------------------------------------------------------- links

    /**
     * A direct link of [videoId] from [client], or null when that client offers nothing usable.
     * [itags] replaces the client's own audio order, for example to ask for video-only formats.
     */
    fun link(context: Context, videoId: String, client: Client, preferM4a: Boolean = false, itags: List<Int>? = null): Link? {
        val formats = directFormats(context, videoId, client) ?: return null
        val order = itags ?: if (preferM4a) client.itags.sortedBy { if (it == 140) 0 else 1 } else client.itags
        val format = order.firstNotNullOfOrNull { itag -> formats.firstOrNull { it.optInt("itag") == itag } } ?: return null
        return Link(videoId, client.name, format.optString("url"), client.userAgent, format.optInt("itag"),
            format.optString("mimeType"), format.optString("contentLength").toLongOrNull() ?: 0L)
    }

    /** Formats of [videoId] with a plain link (no cipher, no `n` challenge), or null when not playable. */
    private fun directFormats(context: Context, videoId: String, client: Client): List<JSONObject>? {
        var data = player(videoId, client, visitorData(context))
        val status = data.str("playabilityStatus", "status")
        if (status != "OK") {
            // A refused visitor id is replaced with the one YouTube just assigned, once.
            val fresh = Uri.decode(data.str("responseContext", "visitorData"))
            Log.i(TAG, "${client.name}: $status ${data.str("playabilityStatus", "reason")}")
            if (fresh.isBlank()) return null
            remember(context, fresh)
            data = player(videoId, client, fresh)
            if (data.str("playabilityStatus", "status") != "OK") return null
        }
        return (data.arr("streamingData", "adaptiveFormats").objects() + data.arr("streamingData", "formats").objects())
            .filter { format ->
                val url = format.optString("url")
                // Ciphered links and `n` challenges need YouTube's player script: never used.
                url.startsWith("https://") && Uri.parse(url).getQueryParameter("n") == null
            }
    }

    /**
     * The highest quality video-only stream of [videoId] this phone can decode, up to 1080p: the
     * tallest resolution, then the highest frame rate, H.264 before VP9 at equal size. 1440p/4K
     * look the same on a phone screen but take 15-25 Mbit/s and ~750 MB of memory to decode: they
     * saturated the connection until Spotify and the song's audio timed out ("sin internet").
     * AV1 and HDR variants are left out (few phones decode them smoothly).
     */
    fun bestVideo(context: Context, videoId: String): Link? {
        val formats = directFormats(context, videoId, videoClient) ?: return null
        val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
        val playable = formats.filter { format ->
            val mime = format.optString("mimeType")
            val codecMime = when {
                mime.startsWith("video/mp4") && mime.contains("avc1") -> android.media.MediaFormat.MIMETYPE_VIDEO_AVC
                mime.startsWith("video/webm") && mime.contains("vp9") -> android.media.MediaFormat.MIMETYPE_VIDEO_VP9
                else -> return@filter false
            }
            if (format.optString("qualityLabel").contains("HDR", ignoreCase = true)) return@filter false
            val width = format.optInt("width"); val height = format.optInt("height")
            if (width <= 0 || height <= 0 || minOf(width, height) > MAX_VIDEO_LINES) return@filter false
            val wanted = android.media.MediaFormat.createVideoFormat(codecMime, width, height)
            format.optInt("fps").takeIf { it > 0 }?.let { wanted.setInteger(android.media.MediaFormat.KEY_FRAME_RATE, it) }
            runCatching { codecs.findDecoderForFormat(wanted) != null }.getOrDefault(false)
        }
        val format = playable.maxWithOrNull(compareBy<JSONObject>({ minOf(it.optInt("width"), it.optInt("height")) },
            { it.optInt("fps") }, { if (it.optString("mimeType").contains("avc1")) 1 else 0 })) ?: return null
        return Link(videoId, videoClient.name, format.optString("url"), videoClient.userAgent, format.optInt("itag"),
            format.optString("mimeType"), format.optString("contentLength").toLongOrNull() ?: 0L)
    }

    private fun player(videoId: String, client: Client, visitorData: String): JSONObject {
        val clientContext = JSONObject(client.context.toString()).put("hl", "en").put("gl", "US").put("visitorData", visitorData)
        val body = JSONObject().put("context", JSONObject().put("client", clientContext)).put("videoId", videoId)
            .put("contentCheckOk", true).put("racyCheckOk", true)
        val response = EngineHttp.post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), mapOf(
            "Content-Type" to "application/json", "User-Agent" to client.userAgent, "Origin" to "https://www.youtube.com",
            "X-YouTube-Client-Name" to client.headerName, "X-YouTube-Client-Version" to client.version,
            "X-Goog-Visitor-Id" to visitorData))
        if (!response.ok) throw IOException("YouTube respondió HTTP ${response.code} (${client.name})")
        return JSONObject(response.body)
    }

    fun warmUp(context: Context) { runCatching { visitorData(context) }.onFailure { Log.w(TAG, "No se obtuvo el identificador de YouTube", it) } }
}
