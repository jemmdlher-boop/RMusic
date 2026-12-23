package com.rmusic.player.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.rmusic.player.playback.OnlinePlaybackRecovery
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * RMusic's built-in music engine: Spotify Web for the catalog (Home, search, albums, artists,
 * playlists, covers) and YouTube Music for audio (online playback and downloads). It is always
 * on; there is nothing to install or enable.
 */
internal object MusicEngine {
    /** Source id stored with every online song, saved queue and download since version 1.5. */
    const val SOURCE = "rmusic-spotify-youtube"
    const val VERSION = "1.0"
    const val NAME = "Spotify + YouTube Music"
    private const val TAG = "RMusicEngine"
    private const val HOME_PREFETCH_TTL_MS = 120_000L
    /** Online playback reads the file in blocks of this size. */
    const val BLOCK_BYTES = 1L * 1024L * 1024L
    /** How many different links (recording × client) a song can fall back to. */
    const val MAX_CANDIDATES = 3

    fun isSource(source: String) = source == SOURCE || source == "spotify-web" || source.isBlank()

    /** What the screens need to know about the engine: search categories and download qualities. */
    val provider: JSONObject = JSONObject()
        .put("id", SOURCE).put("display_name", NAME).put("version", VERSION)
        .put("enabled", true).put("status", "loaded")
        .put("has_metadata_provider", true).put("has_download_provider", true)
        .put("search_behavior", JSONObject().put("filters", JSONArray()
            .put(JSONObject().put("id", "tracks")).put(JSONObject().put("id", "albums"))
            .put(JSONObject().put("id", "artists")).put(JSONObject().put("id", "playlists"))))
        .put("quality_options", JSONArray()
            .put(JSONObject().put("id", "opus").put("label", "Opus · mejor calidad"))
            .put(JSONObject().put("id", "m4a").put("label", "AAC (M4A) · más compatible")))

    fun providers(): List<JSONObject> = listOf(provider)

    // ---------------------------------------------------------------- start-up

    private val warming = AtomicBoolean(false)

    /** Opens the Spotify session and the YouTube visitor id in the background, plus the decoders. */
    fun warmUp(context: Context) {
        NetworkMonitor.start(context)
        if (!warming.compareAndSet(false, true)) return
        val app = context.applicationContext
        thread(name = "RMusicEngineWarmUp", isDaemon = true) {
            val started = SystemClock.elapsedRealtime()
            runCatching { removeOldEngineData(app) }
            SpotifyWeb.warmUp(app)
            YouTubeMusic.warmUp(app)
            Log.w(TAG, "Motor listo en ${SystemClock.elapsedRealtime() - started} ms")
            runCatching { com.rmusic.player.playback.OnlineHeadCache.preload(app) }
            runCatching { android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos }
            for (mime in listOf("audio/opus", "audio/mp4a-latm")) {
                runCatching { android.media.MediaCodec.createDecoderByType(mime).release() }
            }
        }
    }

    /**
     * Phones updated from a version with the old extension engine still keep its packages, private
     * data and storage key. None of it is used any more; songs, playlists and settings live elsewhere.
     */
    private fun removeOldEngineData(context: Context) {
        val prefs = context.getSharedPreferences("rmusic_engine", Context.MODE_PRIVATE)
        if (prefs.getBoolean("old_engine_removed", false)) return
        File(context.noBackupFilesDir, "extension-engine").deleteRecursively()
        File(context.noBackupFilesDir, "extension-storage-key").delete()
        File(context.filesDir, "extensions").deleteRecursively()
        File(context.cacheDir, "extension-registry.json").delete()
        context.getSharedPreferences("rmusic_extension_migration", Context.MODE_PRIVATE).edit().clear().apply()
        runCatching {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("rmusic.extensions.storage")
        }
        prefs.edit().putBoolean("old_engine_removed", true).apply()
    }

    private class HomePrefetch(val createdAt: Long, val result: CompletableFuture<JSONObject>)
    private val homePrefetch = AtomicReference<HomePrefetch?>(null)

    /** Requests the Home shelves in parallel with the first composition of the app. */
    fun prefetchHomeFeed(context: Context) {
        val now = SystemClock.elapsedRealtime()
        val previous = homePrefetch.get()
        if (previous != null && now - previous.createdAt < HOME_PREFETCH_TTL_MS) return
        val entry = HomePrefetch(now, CompletableFuture())
        if (!homePrefetch.compareAndSet(previous, entry)) return
        val app = context.applicationContext
        thread(name = "RMusicHomePrefetch", isDaemon = true) {
            try { entry.result.complete(SpotifyWeb.home(app)) } catch (error: Throwable) { entry.result.completeExceptionally(error) }
        }
    }

    /** The prefetched feed, once, while it is still fresh. */
    fun takePrefetchedHomeFeed(): CompletableFuture<JSONObject>? {
        val entry = homePrefetch.getAndSet(null) ?: return null
        return entry.result.takeIf { SystemClock.elapsedRealtime() - entry.createdAt <= HOME_PREFETCH_TTL_MS }
    }

    // ---------------------------------------------------------------- catalog

    fun homeFeed(context: Context): JSONObject = SpotifyWeb.home(context.applicationContext)

    /** [filter]: null or "all", "tracks", "albums", "artists", "playlists". */
    fun search(context: Context, query: String, filter: String? = null, limit: Int = 30): List<JSONObject> =
        SpotifyWeb.search(context.applicationContext, query.trim().take(200), filter, limit)

    /** Album and playlist: `track_list`. Artist: `top_tracks` and `albums`. */
    /** An artist's photo, most played songs and related artists, in one request. */
    fun artistPreview(context: Context, id: String): JSONObject = SpotifyWeb.artistPreview(context.applicationContext, id)

    fun details(context: Context, kind: String, id: String): JSONObject = when (kind) {
        "album" -> SpotifyWeb.album(context.applicationContext, id)
        "playlist" -> SpotifyWeb.playlist(context.applicationContext, id)
        "artist" -> SpotifyWeb.artist(context.applicationContext, id)
        else -> throw IllegalArgumentException("Tipo no compatible: $kind")
    }

    /** The catalog song with this title and artist (exact title first), for songs known by name only. */
    fun findTrack(context: Context, title: String, artist: String): JSONObject? {
        val items = runCatching { search(context, "$title $artist", "tracks", 12) }.getOrDefault(emptyList())
            .filter { it.optString("item_type") == "track" }
        val wanted = SpotifyWeb.normalize(title)
        return items.firstOrNull { SpotifyWeb.normalize(it.optString("name")) == wanted } ?: items.firstOrNull()
    }

    // ---------------------------------------------------------------- audio

    class Stream(val url: String, val headers: Map<String, String>, val mimeType: String, val candidate: Int, val contentLength: Long)

    // The candidate each (song, skip) last resolved to, so a renewal returns a link of the same file.
    private val chosen = ConcurrentHashMap<String, Int>()

    private fun songData(context: Context, track: JSONObject): Triple<String, String, Long> {
        var name = track.optString("name")
        var artists = track.optString("artists")
        var duration = track.optLong("duration_ms")
        val id = track.optString("spotify_id").ifBlank { track.optString("id") }
        if ((name.isBlank() || artists.isBlank()) && id.length == 22) {
            SpotifyWeb.track(context, id)?.let { name = it.optString("name"); artists = it.optString("artists"); duration = it.optLong("duration_ms") }
        }
        if (name.isBlank()) throw IOException("La canción no tiene título")
        return Triple(name, artists, duration)
    }

    /** Recordings of the song on YouTube Music: the remembered match, or a fresh search. */
    private fun recordings(context: Context, track: JSONObject, fresh: Boolean): List<String> {
        val id = track.optString("spotify_id").ifBlank { track.optString("id") }
        if (!fresh) YouTubeMusic.savedMatch(context, id).takeIf { it.isNotEmpty() }?.let { return it }
        val (name, artists, duration) = songData(context, track)
        val rows = YouTubeMusic.search(context, "$artists $name")
        val found = YouTubeMusic.matches(name, artists, duration, rows)
        if (found.isEmpty()) throw IOException("No hay una coincidencia fiable en YouTube Music")
        YouTubeMusic.rememberMatch(context, id, found)
        return found
    }

    private fun candidates(videos: List<String>) =
        videos.flatMap { video -> YouTubeMusic.clients.map { video to it } }.take(MAX_CANDIDATES)

    /**
     * A direct audio link for an online song. [skip] counts the links the player already rejected:
     * that many usable candidates are passed over, and while the count stays the same the same
     * candidate (the same file) is returned again, so a renewal never switches files.
     */
    fun resolveStream(context: Context, track: JSONObject, skip: Int = 0, preferM4a: Boolean = false): Stream {
        val app = context.applicationContext
        val id = track.optString("spotify_id").ifBlank { track.optString("id") }
        val key = "$id:$skip"
        var videos = recordings(app, track, fresh = false)
        var lastError: Exception? = null
        for (round in 0..1) {
            val list = candidates(videos)
            val remembered = chosen[key]?.takeIf { round == 0 && it < list.size }
            var usable = 0
            for (index in (remembered ?: 0) until list.size) {
                val (video, client) = list[index]
                val link = try { YouTubeMusic.link(app, video, client, preferM4a) } catch (error: Exception) { lastError = error; null } ?: continue
                if (remembered == null && usable++ < skip) continue
                chosen[key] = index
                if (chosen.size > 200) chosen.keys.take(50).forEach(chosen::remove)
                if (index > 0 || video != videos.first()) YouTubeMusic.rememberMatch(app, id, listOf(video) + videos.filter { it != video })
                Log.i(TAG, "Audio: ${link.client} itag=${link.itag} video=${link.videoId} candidato=$index")
                return Stream(link.url, link.headers, link.mimeType.substringBefore(';'), index, link.contentLength)
            }
            // A remembered match that no longer plays is searched again, once.
            val fresh = runCatching { recordings(app, track, fresh = true) }.getOrNull() ?: break
            if (fresh == videos) break
            videos = fresh
        }
        throw IOException("YouTube no entregó audio para esta canción", lastError)
    }

    /**
     * Video-only link of a YouTube clip in the highest quality the phone decodes (up to 4K when
     * YouTube offers it), for the app's own muted video player. Links accept byte ranges but are
     * throttled when read in one long response, so they are read in blocks.
     */
    fun videoStream(context: Context, videoId: String): Stream? {
        val link = YouTubeMusic.bestVideo(context.applicationContext, videoId) ?: return null
        Log.i(TAG, "Video: itag=${link.itag} ${link.mimeType.substringBefore(';')} video=$videoId")
        return Stream(link.url, link.headers, link.mimeType.substringBefore(';'), 0, link.contentLength)
    }

    // ---------------------------------------------------------------- downloads

    class Downloaded(val file: File, val extension: String)

    /**
     * Downloads the song's audio into [directory] in 1 MB ranges. A refused range renews the link of
     * the same file once; after that the next candidate starts over. [progress] gets (bytes, total).
     */
    fun download(context: Context, track: JSONObject, quality: String, directory: File,
                 cancelled: () -> Boolean, progress: (Long, Long) -> Unit): Downloaded {
        val app = context.applicationContext
        var lastError: Exception? = null
        var skip = 0
        while (skip < MAX_CANDIDATES) {
            if (cancelled()) throw java.util.concurrent.CancellationException()
            val stream = try { resolveStream(app, track, skip, preferM4a = quality == "m4a") } catch (error: Exception) { lastError = error; break }
            val attempt = skip++
            val extension = when {
                stream.mimeType.contains("webm") -> "webm"
                stream.mimeType.startsWith("video/") -> "mp4"
                else -> "m4a"
            }
            val output = File(directory, "audio.$extension")
            try {
                fetch(app, track, attempt, stream, output, cancelled, progress)
                return Downloaded(output, if (extension == "webm") "opus" else "m4a")
            } catch (error: java.util.concurrent.CancellationException) { output.delete(); throw error }
            catch (error: Exception) {
                Log.w(TAG, "Descarga con el candidato ${stream.candidate} fallida: ${error.message}")
                output.delete(); lastError = error
                // The connection dropped: the next candidate, a worse match, is not the solution.
                if (OnlinePlaybackRecovery.isConnectionFailure(error)) break
            }
        }
        throw IOException(lastError?.message ?: "No se pudo descargar el audio", lastError)
    }

    private fun fetch(context: Context, track: JSONObject, skip: Int, first: Stream, output: File,
                      cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        var stream = first
        var renewed = false
        var total = stream.contentLength
        var offset = 0L
        RandomAccessFile(output, "rw").use { file ->
            file.setLength(0)
            while (total <= 0 || offset < total) {
                if (cancelled()) throw java.util.concurrent.CancellationException()
                val end = offset + BLOCK_BYTES - 1
                val connection = URL(stream.url).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 15_000; connection.readTimeout = 20_000
                    stream.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                    connection.setRequestProperty("Range", "bytes=$offset-${if (total > 0) minOf(end, total - 1) else end}")
                    val code = connection.responseCode
                    if (code == 403 || code == 410) {
                        if (renewed) throw IOException("YouTube rechazó el enlace (HTTP $code)")
                        renewed = true
                        val fresh = resolveStream(context, track, skip)
                        if (fresh.contentLength > 0 && total > 0 && fresh.contentLength != total) throw IOException("El archivo cambió al renovar el enlace")
                        stream = fresh
                        continue
                    }
                    if (code != 206 && code != 200) throw IOException("YouTube respondió HTTP $code")
                    if (total <= 0) {
                        total = connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                            ?: connection.contentLengthLong.takeIf { code == 200 } ?: -1L
                    }
                    if (code == 200) offset = 0L
                    file.seek(offset)
                    val buffer = ByteArray(64 * 1024)
                    var read = 0L
                    connection.inputStream.use { input ->
                        while (true) {
                            if (cancelled()) throw java.util.concurrent.CancellationException()
                            val count = input.read(buffer)
                            if (count < 0) break
                            file.write(buffer, 0, count)
                            read += count
                        }
                    }
                    if (read == 0L) throw IOException("YouTube cortó la transferencia")
                    offset += read
                    renewed = false
                    progress(offset, total)
                    if (code == 200 || total <= 0 && read < BLOCK_BYTES) break
                } finally { connection.disconnect() }
            }
        }
        if (output.length() <= 0) throw IOException("El audio descargado está vacío")
    }
}
