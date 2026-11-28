package com.rmusic.player.connect

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import com.rmusic.player.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Plays RMusic on a Roku TV of the same Wi-Fi and controls it from the phone, with no server
 * outside the home: the phone finds the TV by SSDP and sends it orders through Roku's External
 * Control Protocol (port 8060); the RMusic channel answers what it plays to the phone's own local
 * server ([LocalConnectServer], `/api/tv-state`). The TV keeps its queue, so the music goes on
 * while the phone sleeps. Only catalog songs (with a Spotify id) can be sent: the TV looks each
 * one up and plays it by itself.
 */
internal object RokuCast {
    private const val TAG = "RMusicCast"
    private const val CHANNEL = "dev"          // A sideloaded channel is always "dev".
    private const val MAX_QUEUE = 50

    data class Device(val ip: String, val name: String)
    data class TvState(val state: String, val index: Int, val id: String, val name: String, val artists: String,
                       val positionMs: Long, val durationMs: Long, val receivedAt: Long) {
        val playing: Boolean get() = state == "playing" || state == "buffering"
        /** Position now, counting the time since the TV reported it while it plays. */
        fun positionNow(): Long = if (state == "playing") (positionMs + SystemClock.elapsedRealtime() - receivedAt)
            .coerceAtMost(if (durationMs > 0) durationMs else Long.MAX_VALUE) else positionMs
    }

    private val _device = MutableStateFlow<Device?>(null)
    /** The TV RMusic plays on, or null when it plays on the phone. */
    val device = _device.asStateFlow()
    private val _state = MutableStateFlow<TvState?>(null)
    val state = _state.asStateFlow()
    /** The queue last sent to the TV, in the TV's order (only songs it can play). */
    @Volatile var queue: List<Song> = emptyList(); private set

    fun spotifyId(song: Song): String? {
        if (song.uri.scheme != "rmusic-online") return null
        val track = runCatching { JSONObject(song.uri.getQueryParameter("track").orEmpty()) }.getOrNull() ?: return null
        if (track.optBoolean("_rmusic_match_only")) return null
        return track.optString("spotify_id").ifBlank { track.optString("id") }.takeIf { it.matches(Regex("[A-Za-z0-9]{22}")) }
    }

    // ---------------------------------------------------------------- discovery

    /** Roku devices on the Wi-Fi, found within about three seconds. */
    suspend fun discover(context: Context): List<Device> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = runCatching { wifi?.createMulticastLock("rmusic-roku")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        val found = linkedSetOf<String>()
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 600
                val search = ("M-SEARCH * HTTP/1.1\r\nHost: 239.255.255.250:1900\r\nMan: \"ssdp:discover\"\r\n" +
                    "ST: roku:ecp\r\nMX: 2\r\n\r\n").toByteArray()
                val group = InetAddress.getByName("239.255.255.250")
                val until = SystemClock.elapsedRealtime() + 3_000
                var sent = 0
                while (SystemClock.elapsedRealtime() < until) {
                    if (sent < 3) { socket.send(DatagramPacket(search, search.size, group, 1900)); sent++ }
                    val buffer = ByteArray(2048)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                    val text = String(packet.data, 0, packet.length)
                    val location = Regex("(?im)^location:\\s*http://([0-9.]+):8060").find(text)?.groupValues?.get(1)
                    if (location != null) found += location
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Búsqueda de televisores fallida: ${error.message}")
        } finally {
            runCatching { lock?.release() }
        }
        found.map { ip -> Device(ip, deviceName(ip)) }
    }

    private fun deviceName(ip: String): String = runCatching {
        val xml = http("GET", "http://$ip:8060/query/device-info").second
        listOf("user-device-name", "friendly-device-name", "model-name").firstNotNullOfOrNull { tag ->
            Regex("<$tag>([^<]+)</$tag>").find(xml)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
        }
    }.getOrNull() ?: "Roku $ip"

    // ---------------------------------------------------------------- orders

    /**
     * Starts [songs] on [target] at [index] (from [positionMs]). Catalog songs travel as Spotify ids
     * (the TV looks them up and plays them itself); songs stored on the phone are served by the
     * phone's local server, converted first when the TV cannot play their format. The TV reads
     * the whole queue from `/api/tv-queue`. Opens the RMusic channel when it is not on screen.
     */
    suspend fun play(context: Context, target: Device, songs: List<Song>, index: Int, positionMs: Long = 0L): Boolean =
        withContext(Dispatchers.IO) {
            if (songs.isEmpty()) return@withContext false
            val app = context.applicationContext
            // The chosen song first, then the ones after it, then the ones before.
            val start = index.coerceIn(0, songs.lastIndex)
            val window = (songs.drop(start) + songs.take(start)).distinctBy { it.id }.take(MAX_QUEUE)
            val session = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
            val base = replyUrl(app)
            val ids = window.associate { song -> song.id to (spotifyId(song) ?: "f-" + java.util.UUID.randomUUID().toString().take(12)) }
            val items = org.json.JSONArray()
            for (song in window) {
                val id = ids.getValue(song.id)
                if (!id.startsWith("f-")) { items.put(JSONObject().put("kind", "spotify").put("id", id)); continue }
                items.put(JSONObject().put("kind", "file").put("id", id)
                    .put("url", "$base/api/media?session=$session&id=$id")
                    .put("format", TvMedia.format(app, song))
                    .put("name", song.title).put("artists", song.artist).put("album", song.album)
                    .put("duration_ms", song.duration)
                    .put("cover_url", "$base/api/cover?session=$session&id=$id"))
            }
            this@RokuCast.session = session
            files = window.filter { ids.getValue(it.id).startsWith("f-") }.associateBy { ids.getValue(it.id) }
            queueJson = JSONObject().put("session", session).put("items", items)
            itemIds = window.map { ids.getValue(it.id) }
            // Songs the TV cannot play as they are get converted in order, the first one right away.
            prepareFiles(app, window.filter { ids.getValue(it.id).startsWith("f-") && TvMedia.nativeFormat(app, it) == null })
            val params = buildMap {
                put("rmusic_cmd", "load")
                put("queue_url", "$base/api/tv-queue?session=$session")
                // Catalog-only queues also go as ids, for a channel without queue_url.
                if (window.all { spotifyId(it) != null }) put("ids", window.joinToString(",") { spotifyId(it)!! })
                put("index", "0")
                put("position_ms", positionMs.toString())
                put("reply", base)
            }
            val ok = send(target, params)
            if (ok) {
                queue = window
                _device.value = target
                _state.value = TvState("buffering", 0, itemIds.first(), window.first().title,
                    window.first().artist, 0L, window.first().duration, SystemClock.elapsedRealtime())
            }
            ok
        }

    // Queue of the current cast session, as the TV reads it, and the phone files it may ask for.
    @Volatile private var session: String = ""
    @Volatile private var queueJson: JSONObject = JSONObject()
    @Volatile private var files: Map<String, Song> = emptyMap()
    @Volatile private var itemIds: List<String> = emptyList()
    private val converter = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "RMusicTvConvert").apply { isDaemon = true } }

    private fun prepareFiles(context: Context, songs: List<Song>) {
        songs.forEach { song -> converter.execute { runCatching { TvMedia.converted(context, song) } } }
    }

    /** The queue for `/api/tv-queue`, only for the current session. */
    fun queueFor(session: String): JSONObject? = queueJson.takeIf { session.isNotBlank() && session == this.session }

    /** A phone song the TV may fetch: only those of the current session. */
    fun fileFor(session: String, id: String): Song? = if (session.isNotBlank() && session == this.session) files[id] else null

    /** The song of the queue the TV reports by its item id (Spotify id, or "f-…" for phone files). */
    fun songFor(id: String, index: Int): Song? = itemIds.indexOf(id).takeIf { it >= 0 }?.let { queue.getOrNull(it) } ?: queue.getOrNull(index)

    suspend fun command(cmd: String, positionMs: Long? = null): Boolean = withContext(Dispatchers.IO) {
        val target = _device.value ?: return@withContext false
        val params = buildMap {
            put("rmusic_cmd", cmd)
            positionMs?.let { put("position_ms", it.toString()) }
        }
        // Answer at once on screen; the TV's report confirms it a moment later.
        _state.value?.let { current ->
            _state.value = when (cmd) {
                "pause" -> current.copy(state = "paused", positionMs = current.positionNow(), receivedAt = SystemClock.elapsedRealtime())
                "resume" -> current.copy(state = "playing", receivedAt = SystemClock.elapsedRealtime())
                "seek" -> current.copy(positionMs = positionMs ?: current.positionMs, receivedAt = SystemClock.elapsedRealtime())
                else -> current
            }
        }
        send(target, params)
    }

    /** Back to the phone. With [stopTv] the TV stops too. */
    suspend fun disconnect(stopTv: Boolean) {
        if (stopTv) runCatching { command("stop") }
        _device.value = null
        _state.value = null
        queue = emptyList()
        session = ""; files = emptyMap(); itemIds = emptyList(); queueJson = JSONObject()
    }

    /** What the TV reports to the phone's local server. */
    fun onReport(body: JSONObject) {
        if (_device.value == null) return
        _state.value = TvState(body.optString("state"), body.optInt("index"), body.optString("id"),
            body.optString("name"), body.optString("artists"), body.optLong("position_ms"), body.optLong("duration_ms"),
            SystemClock.elapsedRealtime())
    }

    private fun send(target: Device, params: Map<String, String>): Boolean {
        val query = params.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val open = runCatching { http("GET", "http://${target.ip}:8060/query/active-app").second }
            .getOrDefault("").contains("id=\"$CHANNEL\"")
        val path = if (open) "input" else "launch/$CHANNEL"
        val code = runCatching { http("POST", "http://${target.ip}:8060/$path?$query").first }
            .onFailure { Log.w(TAG, "La TV no respondió: ${it.message}") }.getOrDefault(-1)
        Log.i(TAG, "Orden ${params["rmusic_cmd"]} a ${target.name} ($path): HTTP $code")
        return code in 200..299
    }

    private fun http(method: String, url: String): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 3_000
            connection.readTimeout = 5_000
            if (method == "POST") { connection.doOutput = true; connection.setFixedLengthStreamingMode(0); connection.outputStream.close() }
            val code = connection.responseCode
            val body = (if (code >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return code to body
        } finally {
            connection.disconnect()
        }
    }

    /** Where the TV reports: the phone's Wi-Fi address and RMusic's local server. */
    private fun replyUrl(context: Context): String {
        val address = NetworkInterface.getNetworkInterfaces().toList()
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress ?: "127.0.0.1"
        LocalConnectServer.start(context.applicationContext)
        return "http://$address:${LocalConnectServer.PORT}/${LocalConnectServer.PATH}"
    }
}
