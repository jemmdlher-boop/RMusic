package com.rmusic.player.connect

import android.content.Context
import com.rmusic.player.DownloadArtwork
import com.rmusic.player.DownloadSearch
import com.rmusic.player.ExtensionRuntime
import gobackend.Gobackend
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** RMusic Connect: catálogo, audio directo y estado compartido dentro de la Wi-Fi. */
internal object LocalConnectServer {
    private const val PORT = 8766
    private const val DISCOVERY_PORT = 8765
    private const val PATH = "rmusic-connect"
    private val catalog = ConcurrentHashMap<String, JSONObject>()
    private val executor = Executors.newCachedThreadPool()
    @Volatile private var started = false
    @Volatile private var peerBase: String? = null
    private var revision = 0L
    private var shared = JSONObject()

    fun start(context: Context) {
        if (started) return
        synchronized(this) { if (started) return; started = true }
        ExtensionRuntime.initialize(context.applicationContext)
        thread(name = "RMusicConnectHttp", isDaemon = true) { serve(context.applicationContext) }
        thread(name = "RMusicConnectDiscovery", isDaemon = true) { discoverPeers() }
        thread(name = "RMusicConnectAdvertise", isDaemon = true) { advertise() }
    }

    fun syncBase(): String = (peerBase ?: "http://127.0.0.1:$PORT/$PATH") + "/api/sync?profile=default"

    private fun localAddresses(): List<String> = NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .filter { !it.isLoopbackAddress && it is java.net.Inet4Address }
        .map { it.hostAddress.orEmpty() }.filter { it.isNotBlank() }

    private fun advertise() {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            while (started) {
                localAddresses().forEach { ip ->
                    val value = JSONObject().put("service", "rmusic-connect").put("version", 1)
                        .put("name", android.os.Build.MODEL).put("device", "android").put("priority", 50)
                        .put("url", "http://$ip:$PORT/$PATH").toString().toByteArray()
                    runCatching { socket.send(DatagramPacket(value, value.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT)) }
                }
                Thread.sleep(1500)
            }
        }
    }

    private fun discoverPeers() {
        runCatching {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true; socket.bind(InetSocketAddress(DISCOVERY_PORT))
                val data = ByteArray(4096)
                while (started) {
                    val packet = DatagramPacket(data, data.size); socket.receive(packet)
                    val value = runCatching { JSONObject(String(packet.data, 0, packet.length)) }.getOrNull() ?: continue
                    if (value.optString("service") == "rmusic-connect" && value.optString("device") == "pc") {
                        peerBase = value.optString("url").takeIf { it.startsWith("http://") }
                    }
                }
            }
        }
    }

    private fun serve(context: Context) {
        runCatching {
            ServerSocket(PORT).use { server ->
                while (started) {
                    val client = server.accept()
                    executor.execute { runCatching { handle(context, client) }; runCatching { client.close() } }
                }
            }
        }
    }

    private fun handle(context: Context, socket: java.net.Socket) {
        socket.soTimeout = 70_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        val first = reader.readLine() ?: return
        val parts = first.split(' '); if (parts.size < 2) return
        val method = parts[0]; val rawTarget = parts[1]
        var length = 0
        while (true) {
            val line = reader.readLine() ?: return
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        val body = if (length > 0) CharArray(length).also { reader.read(it) }.concatToString() else ""
        val target = java.net.URI(rawTarget)
        val route = target.path.split('/').filter { it.isNotBlank() }
        if (route.size < 3 || route[0] != PATH || route[1] != "api") return json(socket, 404, JSONObject().put("error", "Dirección incorrecta."))
        val query = (target.rawQuery ?: "").split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        when (route[2]) {
            "health" -> json(socket, 200, JSONObject().put("ok", true).put("service", "RMusic Connect Android").put("sync", true))
            "sync" -> synchronized(this) {
                if (method == "PUT" || method == "POST") {
                    val value = JSONObject(body.ifBlank { "{}" })
                    val expected = if (value.has("revision")) value.optLong("revision") else revision
                    if (expected != revision) return@synchronized json(socket, 409, JSONObject().put("error", "Conflicto de revisión").put("revision", revision).put("state", shared))
                    shared = value.optJSONObject("state") ?: JSONObject(); revision++
                }
                json(socket, 200, JSONObject().put("revision", revision).put("state", shared))
            }
            "home" -> json(socket, 200, home(context))
            "search" -> json(socket, 200, search(context, query["q"].orEmpty()))
            "detail" -> json(socket, 200, JSONObject().put("items", JSONArray()))
            "warm" -> json(socket, 200, JSONObject().put("ok", true))
            "resolve", "play" -> json(socket, 200, resolve(context, query["id"], query["track"]))
            else -> json(socket, 404, JSONObject().put("error", "Ruta no encontrada."))
        }
    }

    private fun providers(context: Context) = ExtensionRuntime.installed(context)
        .filter { it.optBoolean("enabled") && it.optBoolean("has_metadata_provider") && it.optString("status") != "error" }
        .sortedBy { if (it.optString("id") == ExtensionRuntime.DEFAULT_PROVIDER) 0 else 1 }

    private fun remember(source: String, item: JSONObject): JSONObject? {
        val originalId = item.optString("id"); if (originalId.isBlank()) return null
        val kind = item.optString("item_type", item.optString("type", "track")).lowercase()
        val id = "$source:$kind:$originalId"
        catalog[id] = JSONObject(item.toString()).put("source", source).put("item_type", kind)
        return JSONObject().put("id", id).put("kind", kind).put("title", item.optString("name", item.optString("title", "Sin título")))
            .put("artist", item.optString("artists", item.optString("artist"))).put("art", DownloadArtwork.coverUrl(item))
            .put("duration_ms", item.optLong("duration_ms"))
    }

    private fun home(context: Context): JSONObject {
        for (provider in providers(context)) runCatching {
            val source = provider.getString("id")
            val feed = JSONObject(Gobackend.getExtensionHomeFeedJSONWithRequestID(source, UUID.randomUUID().toString()))
            val sections = feed.optJSONArray("sections") ?: JSONArray()
            val output = JSONArray()
            for (i in 0 until minOf(10, sections.length())) {
                val section = sections.getJSONObject(i); val values = section.optJSONArray("items") ?: JSONArray(); val items = JSONArray()
                for (j in 0 until minOf(20, values.length())) remember(source, values.getJSONObject(j))?.let { items.put(it) }
                if (items.length() > 0) output.put(JSONObject().put("title", section.optString("title", "Descubre")).put("items", items))
            }
            if (output.length() > 0) return JSONObject().put("sections", output)
        }
        return JSONObject().put("sections", JSONArray())
    }

    private fun search(context: Context, query: String): JSONObject {
        if (query.isBlank()) return JSONObject().put("items", JSONArray())
        for (provider in providers(context)) runCatching {
            val source = provider.getString("id")
            val raw = Gobackend.customSearchWithExtensionJSONWithRequestID(source, query.take(160), "{\"limit\":60}", UUID.randomUUID().toString())
            val values = DownloadSearch.items(JSONArray(raw)); val items = JSONArray()
            values.forEach { value -> remember(source, value)?.let { items.put(it) } }
            if (items.length() > 0) return JSONObject().put("items", items)
        }
        return JSONObject().put("items", JSONArray())
    }

    private fun resolve(context: Context, id: String?, packed: String?): JSONObject {
        val incoming = packed?.takeIf { it.isNotBlank() }?.let { JSONObject(it) }
        val original = id?.let { catalog[it] } ?: incoming?.let { value ->
            val composite = value.optString("id"); catalog[composite] ?: value
        } ?: throw IllegalArgumentException("Canción no disponible")
        val source = original.optString("source", incoming?.optString("source").orEmpty())
        val request = ExtensionRuntime.streamRequest(source, original)
        for (provider in ExtensionRuntime.streamProviders(context, source)) runCatching {
            val stream = JSONObject(Gobackend.resolveExtensionStreamJSON(provider.getString("id"), request.toString(), UUID.randomUUID().toString()))
            if (stream.optString("url").isNotBlank()) {
                return JSONObject().put("url", stream.getString("url")).put("mime", stream.optString("mime", "audio/mp4"))
                    .put("http_headers", stream.optJSONObject("headers") ?: JSONObject()).put("direct", true)
                    .put("title", original.optString("name", original.optString("title")))
            }
        }
        throw IllegalStateException("Ninguna extensión entregó audio")
    }

    private fun json(socket: java.net.Socket, status: Int, value: JSONObject) {
        val bytes = value.toString().toByteArray()
        socket.getOutputStream().apply {
            write("HTTP/1.1 $status ${if (status in 200..299) "OK" else "Error"}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
    }
}
