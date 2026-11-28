package com.rmusic.player.playback

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.datasource.DataSpec
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.DownloadArtwork
import com.rmusic.player.data.Song
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal data class OnlineStreamRequest(val source: String, val trackJson: String) {
    val trackIdentity: String = runCatching { JSONObject(trackJson).optString("id").ifBlank { trackJson } }.getOrDefault(trackJson)
    val durationMs: Long = runCatching { JSONObject(trackJson).optLong("duration_ms") }
        .getOrDefault(0L).coerceAtLeast(0L)
    override fun equals(other: Any?): Boolean = other is OnlineStreamRequest && source == other.source && trackIdentity == other.trackIdentity
    override fun hashCode(): Int = 31 * source.hashCode() + trackIdentity.hashCode()
}
// Online streams are always read in bounded ranges; a source that answers with a complete 200
// response is still handled as a normal full response by ExtensionHttpDataSource.
private const val DEFAULT_ONLINE_RANGE_BYTES = MusicEngine.BLOCK_BYTES
internal data class OnlineStream(
    val url: String,
    val headers: Map<String, String>,
    val chunkSize: Long,
    /** True when the link came from the resolver cache instead of a fresh extension call. */
    val reused: Boolean = false,
    /** Resolves the next extension candidate after this URL rejects a block. A reused link
     * instead asks for a fresh link of the same candidate: it may merely have expired. */
    val refresh: (() -> OnlineStream)? = null,
    /**
     * A fresh link of the same candidate, so the same file and size. Googlevideo often refuses a
     * second request on a link with 403 while a new link of the same format serves it: the transfer
     * renews first and only moves to another candidate (another file) when renewing does not help.
     */
    val renew: (() -> OnlineStream)? = null
)

/** Resolve each track on the playback loader thread, only when it is needed. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object OnlineQueue {
    private const val LOG_TAG = "RMusicOnline"
    // Signed provider links carry their own expiry (`expire`), usually hours ahead. A link is
    // reused until shortly before it, so a skipped, replayed or re-prefetched song starts without
    // asking the extension (a full VM + network round trip) again.
    private const val LINK_TTL_MS = 15L * 60L * 1000L
    private const val MAX_LINK_TTL_MS = 4L * 60L * 60L * 1000L
    private const val LINK_EXPIRY_MARGIN_MS = 10L * 60L * 1000L
    private const val MAX_CACHED_LINKS = 48
    private class CachedLink(val stream: OnlineStream, val providerId: String, val resolvedAt: Long, val lifetimeMs: Long)
    private val failures = mutableMapOf<OnlineStreamRequest, MutableMap<String, Int>>()
    // When the engine's first candidate (VISIONOS) ever refuses later blocks with 403, songs start
    // with the next candidate (ANDROID itag 18) for a while.
    private const val FAST_CANDIDATE_PAUSE_MS = 6L * 60L * 60L * 1000L
    private const val ONLINE_PREFS = "rmusic_online"
    private const val FAST_REFUSED_UNTIL = "engine_first_candidate_refused_until"
    private val lastProvider = linkedMapOf<OnlineStreamRequest, String>()
    // Pre-resolution: the extension call (JS VM + provider round trips) is the slowest part of a
    // start, so the songs on screen get their link before they are tapped. A tap then only has to
    // open the HTTP stream, which is what keeps the start under two seconds.
    private const val WARM_UNMETERED = 8
    private const val WARM_METERED = 4
    private const val WARM_MAX_PER_MINUTE = 30
    // Songs whose first block of audio is also saved on the phone (Spotify-style instant start).
    private const val HEADS_UNMETERED = 6
    private const val HEADS_METERED = 2
    private const val WAIT_FOR_WARM_MS = 12_000L
    // Two songs are prepared at a time: the extension's network round trips overlap.
    private const val WARM_WORKERS = 2
    // A head waits this long for the song that is playing to have its next blocks saved.
    private const val QUIET_NETWORK_WAIT_MS = 20_000L
    private val warmExecutor = ThreadPoolExecutor(WARM_WORKERS, WARM_WORKERS, 30L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { task ->
        Thread(task, "RMusicLinkWarmUp").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }.apply { allowCoreThreadTimeOut(true) }
    private val warmGeneration = AtomicInteger()
    private val warmInFlight = ConcurrentHashMap<OnlineStreamRequest, CompletableFuture<Unit>>()
    private val foregroundResolves = AtomicInteger()
    private val warmStamps = ArrayDeque<Long>()
    // Access-ordered, so the least recently used link is the one that makes room.
    private val links = LinkedHashMap<OnlineStreamRequest, CachedLink>(16, 0.75f, true)
    private fun descriptor(uri: Uri) = OnlineStreamRequest(
        uri.getQueryParameter("source").orEmpty(), uri.getQueryParameter("track").orEmpty())

    private val rejectedAt = mutableMapOf<OnlineStreamRequest, Long>()

    @Synchronized private fun reject(key: OnlineStreamRequest) {
        // The link that just failed must never be served again.
        links.remove(key)
        rejectedAt[key] = SystemClock.elapsedRealtime()
        while (rejectedAt.size > 32) rejectedAt.remove(rejectedAt.keys.first())
        val provider = lastProvider[key] ?: return
        val counts = failures.getOrPut(key) { mutableMapOf() }
        counts[provider] = (counts[provider] ?: 0) + 1
        Log.w(LOG_TAG, "Descartando candidato de $provider; siguiente índice=${counts[provider]}")
    }

    /**
     * Called by the player after a failure. When the transfer has just moved this song to another
     * candidate, that failure is the consequence of the switch, not of the new candidate: skipping it
     * too would leave the song without any audio.
     */
    @Synchronized fun reject(uri: Uri) {
        val key = descriptor(uri)
        val last = rejectedAt[key]
        if (last != null && SystemClock.elapsedRealtime() - last < 20_000L) {
            Log.i(LOG_TAG, "El candidato acaba de cambiar; se conserva para el reintento")
            return
        }
        reject(key)
    }

    @Synchronized fun clearRecovery() { failures.clear() }

    private fun fastCandidateRefused(context: Context): Boolean =
        context.getSharedPreferences(ONLINE_PREFS, Context.MODE_PRIVATE).getLong(FAST_REFUSED_UNTIL, 0L) > System.currentTimeMillis()

    private fun markFastCandidateRefused(context: Context) {
        Log.w(LOG_TAG, "El primer candidato no admite bloques; se usará el siguiente durante 6 h")
        context.getSharedPreferences(ONLINE_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(FAST_REFUSED_UNTIL, System.currentTimeMillis() + FAST_CANDIDATE_PAUSE_MS).apply()
    }

    @Synchronized private fun forgetLink(key: OnlineStreamRequest) { links.remove(key) }

    @Synchronized private fun rememberProvider(key: OnlineStreamRequest, providerId: String) {
        lastProvider[key] = providerId
        while (lastProvider.size > 32) {
            val oldest = lastProvider.keys.first()
            lastProvider.remove(oldest)
            failures.remove(oldest)
        }
    }

    @Synchronized private fun storeLink(key: OnlineStreamRequest, link: CachedLink) {
        links[key] = link
        while (links.size > MAX_CACHED_LINKS) links.remove(links.keys.first())
    }

    /** The cached link for this song, unless it is old or something indicates it went bad. */
    @Synchronized private fun peekLink(key: OnlineStreamRequest): CachedLink? {
        // After a failure the next candidate is wanted, never the link that was just rejected.
        if (failures[key]?.isNotEmpty() == true) return null
        val link = links[key] ?: return null
        val expired = SystemClock.elapsedRealtime() - link.resolvedAt > link.lifetimeMs
        if (expired) { links.remove(key); return null }
        return link
    }

    /** Discards an online cache entry that ended before the provider's duration. */
    fun discard(context: Context, uri: Uri) {
        if (uri.scheme != "rmusic-online") return
        val request = descriptor(uri)
        if (request.source.isBlank() || request.trackJson.isBlank()) return
        forgetLink(request)
        OnlineTrackCache.discard(context, request)
    }

    /** Starts the selected online track before Media3 opens its data source.
     * Search, album, playlist and home playback all use this same path. */
    fun startPlayback(context: Context, uri: Uri) {
        if (uri.scheme != "rmusic-online") return
        val request = descriptor(uri)
        if (request.source.isBlank() || request.trackJson.isBlank()) return
        OnlineTrackCache.start(context, request, resolve = { resolveStream(context, request) },
            renew = { resolveStream(context, request, useLinkCache = false) })
    }

    /**
     * Queue one following online item while the selected track is preparing.
     * Every screen enters playback through PlayerController, so this covers
     * home, search results, albums and playlists without changing their UI.
     */
    fun prefetchNext(context: Context, queue: List<Song>, selectedIndex: Int) {
        val next = queue.drop((selectedIndex + 1).coerceAtLeast(0))
            .firstOrNull { it.uri.scheme == "rmusic-online" } ?: return
        prefetch(context, next.uri)
    }

    /**
     * Called by the player service on every item change with the item that plays next, so an
     * automatic advance or a skip also finds the following song already resolved and warm.
     */
    fun prefetchUpcoming(context: Context, uri: Uri?) {
        if (uri != null) prefetch(context, uri)
    }

    private fun prefetch(context: Context, uri: Uri) {
        if (uri.scheme != "rmusic-online") return
        val request = descriptor(uri)
        if (request.source.isBlank() || request.trackJson.isBlank()) return
        OnlineTrackCache.start(context, request, resolve = { resolveStream(context, request) }, prioritize = false,
            renew = { resolveStream(context, request, useLinkCache = false) })
    }

    fun song(source: String, track: JSONObject): Song {
        val uri = Uri.Builder().scheme("rmusic-online").authority("track")
            .appendQueryParameter("source", source).appendQueryParameter("track", track.toString()).build()
        val id = -1L - ("$source:${track.getString("id")}".hashCode().toLong() and 0xffffffffL)
        return Song(id, track.optString("name"), track.optString("artists"), track.optString("album_name"),
            duration = track.optLong("duration_ms"), dateAdded = 0, uri = uri,
            artworkUri = Uri.parse(DownloadArtwork.coverUrl(track)))
    }

    fun resolve(context: Context, spec: DataSpec): DataSpec {
        if (spec.uri.scheme != "rmusic-online") return spec
        try {
            val source = spec.uri.getQueryParameter("source").orEmpty()
            val descriptor = OnlineStreamRequest(source, spec.uri.getQueryParameter("track") ?: throw IOException("Missing track"))
            OnlineTrackCache.cached(context, descriptor)?.let { return spec.buildUpon().setUri(it).build() }
            // Media3 reads the cache after its initial reserve is ready while
            // the worker continues fetching later bytes in the background.
            return spec.buildUpon().setUri(
                OnlineTrackCache.start(context, descriptor, resolve = { resolveStream(context, descriptor) },
                    renew = { resolveStream(context, descriptor, useLinkCache = false) })
            ).build()
        } catch (error: Exception) {
            throw IOException("No se pudo preparar la canción en línea", error)
        }
    }

    /**
     * Resolves, in the background, the links of the first songs a screen shows (Home shelves,
     * search results, an album or playlist). Only links are fetched (a few KB), never audio. A newer
     * screen replaces the pending work of the previous one, a song the user picks always goes first,
     * and a per-minute cap keeps the provider from seeing bursts.
     */
    fun warmLinks(context: Context, source: String, tracks: List<JSONObject>) {
        if (source.isBlank() || tracks.isEmpty()) return
        val app = context.applicationContext
        val metered = isMetered(app)
        val limit = if (metered) WARM_METERED else WARM_UNMETERED
        val heads = if (metered) HEADS_METERED else HEADS_UNMETERED
        val requests = tracks.asSequence()
            .filter { it.optString("item_type", it.optString("type", "track")).lowercase() in setOf("track", "tracks", "song", "songs") }
            .filter { it.optString("id").isNotBlank() }
            .map { OnlineStreamRequest(source, it.toString()) }
            .distinct().take(limit).toList()
        if (requests.isEmpty()) return
        val generation = warmGeneration.incrementAndGet()
        val cursor = AtomicInteger()
        repeat(WARM_WORKERS) { runCatching { warmExecutor.execute { warm(app, requests, generation, heads, cursor) } } }
    }

    private fun warm(app: Context, requests: List<OnlineStreamRequest>, generation: Int, heads: Int, cursor: AtomicInteger) {
        while (true) {
            val index = cursor.getAndIncrement()
            if (index >= requests.size || warmGeneration.get() != generation) return
            val request = requests[index]
            // A song the user just picked is resolving: leave the engine and the network to it.
            while (foregroundResolves.get() > 0 && warmGeneration.get() == generation) Thread.sleep(100L)
            if (warmGeneration.get() != generation) return
            if (OnlineTrackCache.cached(app, request) != null) continue
            val key = OnlineTrackCache.keyOf(request)
            // A saved head already carries its own link: nothing else is needed to start at once.
            if (OnlineHeadCache.has(app, key)) continue
            var link = peekLink(request)?.stream
            if (link == null) {
                if (!takeWarmPermit()) return
                val pending = CompletableFuture<Unit>()
                if (warmInFlight.putIfAbsent(request, pending) != null) continue
                try {
                    link = runCatching { resolveStream(app, request, warming = true) }
                        .onFailure { Log.i(LOG_TAG, "Pre-resolución omitida: ${it.message}") }.getOrNull()
                } finally {
                    warmInFlight.remove(request, pending)
                    pending.complete(Unit)
                }
            }
            // The first songs on screen also get their first block saved on the phone, once the
            // song that is playing has its next blocks (it always keeps the bandwidth first).
            if (index < heads && link != null && awaitQuietNetwork(generation)) {
                runCatching { OnlineHeadCache.fetch(app, key, link) }
                    .onFailure { Log.i(LOG_TAG, "Inicio no precargado: ${it.message}") }
            }
        }
    }

    private fun awaitQuietNetwork(generation: Int): Boolean {
        val deadline = SystemClock.elapsedRealtime() + QUIET_NETWORK_WAIT_MS
        while (OnlineTrackCache.foregroundBusy() || foregroundResolves.get() > 0) {
            if (warmGeneration.get() != generation || SystemClock.elapsedRealtime() > deadline) return false
            Thread.sleep(200L)
        }
        return warmGeneration.get() == generation
    }

    @Synchronized private fun takeWarmPermit(): Boolean {
        val now = SystemClock.elapsedRealtime()
        while (warmStamps.isNotEmpty() && now - warmStamps.first() > 60_000L) warmStamps.removeFirst()
        if (warmStamps.size >= WARM_MAX_PER_MINUTE) return false
        warmStamps.addLast(now)
        return true
    }

    /** Until shortly before the link's own `expire`, within sane bounds; 15 minutes without one. */
    private fun linkLifetimeMs(url: String): Long {
        val expiry = linkExpiryWallMs(url) ?: return LINK_TTL_MS
        return (expiry - System.currentTimeMillis() - LINK_EXPIRY_MARGIN_MS).coerceIn(0L, MAX_LINK_TTL_MS)
    }

    private fun isMetered(context: Context): Boolean = runCatching {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered
    }.getOrDefault(true)

    /** A link resolved moments ago for this very song, served without calling the extension. */
    private fun cachedLink(context: Context, descriptor: OnlineStreamRequest): OnlineStream? {
        val link = peekLink(descriptor) ?: return null
        rememberProvider(descriptor, link.providerId)
        Log.i(LOG_TAG, "Reutilizando enlace de ${link.providerId}")
        // If the provider no longer accepts it, ask for a fresh link of the same candidate; the
        // candidate itself was never at fault, so it is not counted as a failure.
        val renew = { resolveStream(context, descriptor, useLinkCache = false) }
        return link.stream.copy(reused = true, refresh = renew, renew = renew)
    }

    private fun resolveStream(
        context: Context,
        descriptor: OnlineStreamRequest,
        rejectPreviousCandidate: Boolean = false,
        useLinkCache: Boolean = true,
        warming: Boolean = false
    ): OnlineStream {
        // Links live in a process-wide cache, so they must not keep an Activity or Service alive.
        val app = context.applicationContext
        if (rejectPreviousCandidate) reject(descriptor)
        else if (!useLinkCache) forgetLink(descriptor)
        else {
            cachedLink(app, descriptor)?.let {
                if (!warming) PlaybackDiagnostics.note(OnlineTrackCache.keyOf(descriptor), "enlace preparado")
                return it
            }
            // The background pre-resolution of this very song is already under way: join it
            // instead of paying for a second, slower, extension call.
            if (!warming) warmInFlight[descriptor]?.let { pending ->
                val waitStarted = SystemClock.elapsedRealtime()
                runCatching { pending.get(WAIT_FOR_WARM_MS, TimeUnit.MILLISECONDS) }
                cachedLink(app, descriptor)?.let {
                    PlaybackDiagnostics.note(OnlineTrackCache.keyOf(descriptor),
                        "enlace en preparación (%.1f s)".format(java.util.Locale.getDefault(), (SystemClock.elapsedRealtime() - waitStarted) / 1000.0))
                    return it
                }
            }
        }
        if (!warming) foregroundResolves.incrementAndGet()
        val startedAt = SystemClock.elapsedRealtime()
        try {
            return resolveFromExtension(context, app, descriptor).also {
                if (!warming) PlaybackDiagnostics.note(OnlineTrackCache.keyOf(descriptor),
                    "enlace nuevo (%.1f s)".format(java.util.Locale.getDefault(), (SystemClock.elapsedRealtime() - startedAt) / 1000.0))
            }
        } finally {
            if (!warming) foregroundResolves.decrementAndGet()
        }
    }

    private fun resolveFromExtension(context: Context, app: Context, descriptor: OnlineStreamRequest): OnlineStream {
        val original = JSONObject(descriptor.trackJson)
        // Songs known by title and artist only (another device, an old queue) are looked up first.
        val track = if (original.optBoolean("_rmusic_match_only"))
            MusicEngine.findTrack(context, original.optString("name"), original.optString("artists"))
                ?: throw IOException("No se encontró esta canción en el catálogo en línea")
        else original
        val providerId = MusicEngine.SOURCE
        val skipped = maxOf(synchronized(this) { failures[descriptor]?.get(providerId) ?: 0 },
            if (fastCandidateRefused(app)) 1 else 0)
        if (skipped >= MusicEngine.MAX_CANDIDATES) throw IOException("No hay más audio disponible para esta canción")
        Log.i(LOG_TAG, "Resolviendo audio; candidato=$skipped")
        val stream = MusicEngine.resolveStream(app, track, skipped)
        val result = OnlineStream(stream.url, stream.headers, DEFAULT_ONLINE_RANGE_BYTES,
            // Only the transfer calls this, after fresh links of this format kept refusing blocks.
            refresh = {
                if (skipped == 0) markFastCandidateRefused(app)
                resolveStream(app, descriptor, rejectPreviousCandidate = true)
            },
            renew = { resolveStream(app, descriptor, useLinkCache = false) })
        rememberProvider(descriptor, providerId)
        storeLink(descriptor, CachedLink(result, providerId, SystemClock.elapsedRealtime(), linkLifetimeMs(stream.url)))
        return result
    }
}
