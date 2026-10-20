package com.rmusic.player.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.datasource.DataSpec
import com.rmusic.player.ExtensionRuntime
import com.rmusic.player.DownloadArtwork
import com.rmusic.player.data.Song
import gobackend.Gobackend
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

internal data class OnlineStreamRequest(val source: String, val trackJson: String) {
    val trackIdentity: String = runCatching { JSONObject(trackJson).optString("id").ifBlank { trackJson } }.getOrDefault(trackJson)
    val durationMs: Long = runCatching { JSONObject(trackJson).optLong("duration_ms") }
        .getOrDefault(0L).coerceAtLeast(0L)
    override fun equals(other: Any?): Boolean = other is OnlineStreamRequest && source == other.source && trackIdentity == other.trackIdentity
    override fun hashCode(): Int = 31 * source.hashCode() + trackIdentity.hashCode()
}
// Some extensions omit `chunk_size` even when the provider only releases the
// first megabyte unless Range is explicitly requested.  Always use a bounded
// range reader for online streams; sources that return a complete 200 response
// are still handled as a normal full response by ExtensionHttpDataSource.
private const val DEFAULT_ONLINE_RANGE_BYTES = 1L * 1024L * 1024L
internal data class OnlineStream(
    val url: String,
    val headers: Map<String, String>,
    val chunkSize: Long,
    /** Resolves the next extension candidate after this URL rejects a block. */
    val refresh: (() -> OnlineStream)? = null
)

/** Resolve each track on the playback loader thread, only when it is needed. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object OnlineQueue {
    private const val LOG_TAG = "RMusicOnline"
    private val failures = mutableMapOf<OnlineStreamRequest, MutableMap<String, Int>>()
    private val lastProvider = linkedMapOf<OnlineStreamRequest, String>()
    private fun descriptor(uri: Uri) = OnlineStreamRequest(
        uri.getQueryParameter("source").orEmpty(), uri.getQueryParameter("track").orEmpty())

    @Synchronized private fun reject(key: OnlineStreamRequest) {
        val provider = lastProvider[key] ?: return
        val counts = failures.getOrPut(key) { mutableMapOf() }
        counts[provider] = (counts[provider] ?: 0) + 1
        Log.w(LOG_TAG, "Descartando candidato de $provider; siguiente índice=${counts[provider]}")
    }

    fun reject(uri: Uri) = reject(descriptor(uri))

    @Synchronized fun clearRecovery() { failures.clear() }

    /** Discards an online cache entry that ended before the provider's duration. */
    fun discard(context: Context, uri: Uri) {
        if (uri.scheme != "rmusic-online") return
        val request = descriptor(uri)
        if (request.source.isBlank() || request.trackJson.isBlank()) return
        OnlineTrackCache.discard(context, request)
    }

    /** Starts the selected online track before Media3 opens its data source.
     * Search, album, playlist and home playback all use this same path. */
    fun startPlayback(context: Context, uri: Uri) {
        if (uri.scheme != "rmusic-online") return
        val request = descriptor(uri)
        if (request.source.isBlank() || request.trackJson.isBlank()) return
        OnlineTrackCache.start(context, request, resolve = { resolveStream(context, request) })
    }

    /**
     * Queue one following online item while the selected track is preparing.
     * Every screen enters playback through PlayerController, so this covers
     * home, search results, albums and playlists without changing their UI.
     */
    fun prefetchNext(context: Context, queue: List<Song>, selectedIndex: Int) {
        val next = queue.drop((selectedIndex + 1).coerceAtLeast(0))
            .firstOrNull { it.uri.scheme == "rmusic-online" } ?: return
        val request = descriptor(next.uri)
        if (request.source.isBlank() || request.trackJson.isBlank()) return
        OnlineTrackCache.start(context, request, resolve = { resolveStream(context, request) }, prioritize = false)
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
                OnlineTrackCache.start(context, descriptor, resolve = { resolveStream(context, descriptor) })
            ).build()
        } catch (error: Exception) {
            throw IOException("No se pudo preparar la canción en línea", error)
        }
    }

    private fun resolveStream(
        context: Context,
        descriptor: OnlineStreamRequest,
        rejectPreviousCandidate: Boolean = false
    ): OnlineStream {
        if (rejectPreviousCandidate) reject(descriptor)
        val original = JSONObject(descriptor.trackJson)
        val match = if (original.optBoolean("_rmusic_match_only"))
            ExtensionRuntime.findTrack(context, original.optString("name"), original.optString("artists")) else null
        if (original.optBoolean("_rmusic_match_only") && match == null) throw IOException("No se encontró esta canción en el catálogo en línea")
        val track = match?.second ?: original
        val request = ExtensionRuntime.streamRequest(match?.first ?: descriptor.source, track)
        val providers = ExtensionRuntime.streamProviders(context, descriptor.source)
        for (provider in providers) {
            val providerId = provider.getString("id")
            val skipped = synchronized(this) { failures[descriptor]?.get(providerId) ?: 0 }
            if (skipped >= 3) continue
            Log.i(LOG_TAG, "Resolviendo audio con $providerId; candidato=$skipped")
            request.put("stream_skip_candidates", skipped)
            val stream = runCatching { JSONObject(Gobackend.resolveExtensionStreamJSON(
                provider.getString("id"), request.toString(), UUID.randomUUID().toString())) }.getOrNull() ?: continue
            val url = stream.optString("url")
            if (url.isBlank()) continue
            val rawHeaders = stream.optJSONObject("headers") ?: JSONObject()
            val headers = rawHeaders.keys().asSequence().associateWith { rawHeaders.getString(it) }
            val chunkSize = stream.optLong("chunk_size")
                .takeIf { it > 0L }
                ?: DEFAULT_ONLINE_RANGE_BYTES
            val result = OnlineStream(url, headers, chunkSize) {
                resolveStream(context, descriptor, rejectPreviousCandidate = true)
            }
            synchronized(this) {
                lastProvider[descriptor] = providerId
                while (lastProvider.size > 32) {
                    val oldest = lastProvider.keys.first()
                    lastProvider.remove(oldest)
                    failures.remove(oldest)
                }
            }
            return result
        }
        throw IOException("No hay audio disponible para esta canción")
    }
}
