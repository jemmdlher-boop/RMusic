package com.rmusic.player

import android.net.Uri
import android.util.Log
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.playback.ContentRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale

/**
 * Finds the official music video of a song on YouTube. Only a video that clearly is the song's
 * clip counts (title, artist, duration and an "official video" signal); lyric videos, audio
 * uploads, live versions and covers are ignored, so a song without a clip shows no video.
 */
internal object MusicVideoFinder {
    private const val LOG_TAG = "RMusicVideo"
    private val cache = object : LinkedHashMap<String, List<String>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 64
    }
    private val positive = listOf("official video", "official music video", "video oficial", "videoclip", "video clip",
        "music video", "clip officiel", "videoclipe", "(video)", "[video]", "official mv", " mv")
    private val negative = listOf("lyric", "letra", "audio", "visualizer", "visualiser", "en vivo", "live", "cover",
        "karaoke", "reaction", "reaccion", "instrumental", "8d", "slowed", "sped up", "remix", "tutorial", "acustico", "acoustic")

    /** Up to three embeddable candidates, best first; empty when the song has no clear clip. */
    suspend fun find(title: String, artist: String, durationMs: Long): List<String> {
        val key = "${normalized(title)}|${normalized(artist)}"
        synchronized(cache) { cache[key] }?.let { return it }
        val result = withContext(Dispatchers.IO) {
            runCatching { search("$artist $title video oficial", title, artist, durationMs) }
                .onFailure { Log.i(LOG_TAG, "Búsqueda de video no disponible: ${it.message}") }
                .getOrNull()
        } ?: return emptyList() // A network failure is not remembered: the next opening tries again.
        synchronized(cache) { cache[key] = result }
        Log.i(LOG_TAG, if (result.isEmpty()) "Sin videoclip oficial para \"$title\"" else "Videoclip de \"$title\": ${result.first()}")
        return result
    }

    private fun search(query: String, title: String, artist: String, durationMs: Long): List<String> {
        val body = JSONObject()
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB").put("clientVersion", "2.20241126.01.00")
                .put("hl", "es").put("gl", "US")))
            .put("query", query)
            .put("params", "EgIQAQ==") // Only videos.
        val connection = (URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Origin", "https://www.youtube.com")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            // Not an answer about this song: it must not be remembered as "no video".
            if (connection.responseCode !in 200..299) throw IOException("YouTube respondió HTTP ${connection.responseCode}")
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val videos = mutableListOf<JSONObject>()
            collectVideos(json, videos)
            val mainArtist = artist.split(",", "&", " feat", " ft.", " x ").first().trim()
            return videos.mapNotNull { video ->
                val id = video.optString("videoId").takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return@mapNotNull null
                val name = text(video.optJSONObject("title"))
                val channel = text(video.optJSONObject("ownerText")).ifBlank { text(video.optJSONObject("longBylineText")) }
                val length = parseLength(video.optJSONObject("lengthText")?.optString("simpleText").orEmpty())
                val views = video.optJSONObject("viewCountText")?.let(::text).orEmpty().filter(Char::isDigit).toLongOrNull() ?: 0L
                val badges = video.optJSONArray("ownerBadges")?.toString().orEmpty()
                val verified = "BADGE_STYLE_TYPE_VERIFIED" in badges
                score(name, channel, verified, length, views, title, mainArtist, durationMs)?.let { id to it }
            }.sortedByDescending { it.second }.map { it.first }.distinct().take(3)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Only the artist's own channel (or its VEVO channel) counts: re-uploads often claim to be the
     * "official video". The clip must also look like one: an "official video" title, a VEVO upload,
     * or the usual "Artist - Title" name. Among the matches, YouTube's most watched one wins.
     */
    private fun score(name: String, channel: String, verified: Boolean, lengthMs: Long, views: Long, title: String, artist: String, durationMs: Long): Double? {
        val lowerName = " ${normalized(name)} "
        val songTitle = normalized(title.substringBefore(" (").substringBefore(" - "))
        if (overlap(songTitle, lowerName) < .7) return null
        val rawName = name.lowercase(Locale.ROOT)
        if (negative.any { it in rawName && it !in title.lowercase(Locale.ROOT) }) return null
        val channelName = normalized(channel)
        if (channelName.endsWith(" topic") || channelName == "topic") return null // Auto-generated audio.
        val vevo = channelName.replace(" ", "").endsWith("vevo")
        val artistChannel = vevo || overlap(artist, channelName) >= .8
        val labelled = positive.any { it in rawName }
        // Record labels publish many official clips (DEL Records, for example): a verified channel
        // counts when the title names the artist and says it is the official video.
        val labelChannel = !artistChannel && verified && labelled && overlap(artist, name) >= .8
        if (!artistChannel && !labelChannel) return null
        val artistDashTitle = " - " in name && overlap(artist, name.substringBefore(" - ")) >= .5
        if (!labelled && !vevo && !artistDashTitle) return null
        // A clip may carry an intro or an ending, but not a different length altogether.
        if (durationMs > 0 && lengthMs > 0 && (lengthMs < durationMs - 20_000 || lengthMs > durationMs + 120_000)) return null
        val closeness = if (durationMs > 0 && lengthMs > 0) 1.0 - minOf(1.0, kotlin.math.abs(lengthMs - durationMs) / 60_000.0) else .5
        return (if (labelled) 1.5 else 0.0) + (if (artistChannel) 1.0 else 0.0) + kotlin.math.log10(views + 1.0) * .5 + closeness
    }

    private fun collectVideos(value: Any?, out: MutableList<JSONObject>) {
        when (value) {
            is JSONObject -> {
                value.optJSONObject("videoRenderer")?.let { out.add(it) }
                value.keys().forEach { key -> if (key != "videoRenderer") collectVideos(value.opt(key), out) }
            }
            is JSONArray -> for (i in 0 until value.length()) collectVideos(value.opt(i), out)
        }
    }

    private fun text(value: JSONObject?): String {
        if (value == null) return ""
        value.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs = value.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    private fun parseLength(text: String): Long = runCatching {
        text.split(":").map { it.trim().toLong() }.fold(0L) { total, part -> total * 60 + part } * 1000L
    }.getOrDefault(0L)

    private fun normalized(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun overlap(words: String, target: String): Double {
        val parts = normalized(words).split(" ").filter { it.isNotBlank() }
        if (parts.isEmpty()) return 0.0
        val haystack = " ${normalized(target)} "
        return parts.count { " $it " in haystack }.toDouble() / parts.size
    }
}

/**
 * The song's music video, played by RMusic itself (Media3) from the direct YouTube link, muted
 * and kept in step with the audio. YouTube's own player is not used, so none of its interface
 * appears (title, channel, play/pause button, logo, "more videos").
 *
 * - [background]: the clip covers the whole area (cropped at the sides like a cover), sharp but
 *   a little darkened, and fades in over 2.5 s once its first frame is on screen ([onPlaying]).
 * - Otherwise it fits the area (16:9). [onDoubleTap] is called on a double tap.
 * [onUnavailable] fires when none of the candidates offers a playable video.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun MusicVideoPlayer(
    videoIds: List<String>,
    positionMs: Long,
    playing: Boolean,
    modifier: Modifier = Modifier,
    background: Boolean = false,
    onReady: () -> Unit = {},
    onPlaying: () -> Unit = {},
    onUnavailable: () -> Unit,
    onDoubleTap: (() -> Unit)? = null,
    audioPosition: () -> Long = { positionMs }
) {
    val context = LocalContext.current.applicationContext
    val currentReady by rememberUpdatedState(onReady)
    val currentPlaying by rememberUpdatedState(onPlaying)
    val currentUnavailable by rememberUpdatedState(onUnavailable)
    val currentDoubleTap by rememberUpdatedState(onDoubleTap)
    val currentAudio by rememberUpdatedState(audioPosition)
    var stream by remember(videoIds, background) { mutableStateOf<MusicEngine.Stream?>(null) }
    LaunchedEffect(videoIds, background) {
        val found = withContext(Dispatchers.IO) {
            videoIds.firstNotNullOfOrNull { id ->
                runCatching { MusicEngine.videoStream(context, id) }
                    .onFailure { Log.i("RMusicVideo", "Video no disponible ($id): ${it.message}") }.getOrNull()
            }
        }
        if (found == null) currentUnavailable() else stream = found
    }
    val tap = if (onDoubleTap != null) Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { currentDoubleTap?.invoke() }) } else Modifier
    val link = stream
    if (link == null) {
        Box(modifier.then(tap))
        return
    }
    val startAt = remember(link) { positionMs }
    val player = remember(link) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory { BlockHttpDataSource(link.headers) })
            // A short video reserve (10-25 s, not the default 50 s): the clip never takes the
            // bandwidth the song's audio and the catalog need.
            .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(10_000, 25_000, 1_500, 2_500).build())
            .build().apply {
                volume = 0f
                setMediaItem(MediaItem.fromUri(link.url))
                seekTo(startAt)
                playWhenReady = playing
                prepare()
            }
    }
    var shown by remember(player) { mutableStateOf(false) }
    var aspect by remember(player) { mutableFloatStateOf(16f / 9f) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!shown) { shown = true; currentReady() }
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
            override fun onPlayerError(error: PlaybackException) {
                Log.i("RMusicVideo", "El video se detuvo: ${error.errorCodeName}")
                currentUnavailable()
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    // Keeps the clip on the audio four times a second, against the audio's exact position. A small
    // drift is absorbed by playing the video up to 12 % faster or slower (no visible jump); only a
    // large one (a seek, a stall) jumps, slightly ahead so the clip lands in step once it has loaded.
    LaunchedEffect(player, playing) {
        player.playWhenReady = playing
        while (true) {
            val audio = currentAudio()
            val duration = player.duration
            val inside = duration == C.TIME_UNSET || audio < duration
            if (inside && player.playbackState == Player.STATE_READY) {
                val drift = player.currentPosition - audio
                when {
                    kotlin.math.abs(drift) > 1_200 -> {
                        player.setPlaybackSpeed(1f)
                        player.seekTo(audio + if (playing) 350 else 0)
                    }
                    playing && kotlin.math.abs(drift) > 40 -> player.setPlaybackSpeed((1f - drift / 2_500f).coerceIn(.88f, 1.12f))
                    else -> if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f)
                }
            }
            kotlinx.coroutines.delay(250)
        }
    }
    // Many clips carry black cinema bands inside the file (a 2.4:1 picture in a 16:9 frame). The
    // clip stays invisible until those bands (if any) are measured, so it appears already cropped
    // from its first second, never changing size on screen: the background fills the vertical
    // screen, and the clip on screen (and in landscape full screen) grows until the picture
    // touches the sides. The check takes at most 1.2 s; later frames can only make the crop
    // smaller (a dark scene mistaken for bands at the start), gently.
    var texture by remember(player) { mutableStateOf<TextureView?>(null) }
    var bandZoom by remember(player) { mutableFloatStateOf(1f) }
    var revealed by remember(player) { mutableStateOf(false) }
    LaunchedEffect(player, shown) {
        if (!shown) return@LaunchedEffect
        var smallest: Float? = null
        val started = android.os.SystemClock.elapsedRealtime()
        while (smallest == null && android.os.SystemClock.elapsedRealtime() - started < 1_200L) {
            smallest = texture?.let(::letterbox)
            if (smallest == null) kotlinx.coroutines.delay(120)
        }
        smallest?.let { bandZoom = zoomFor(it) }
        revealed = true
        currentPlaying()
        for (wait in listOf(2_500L, 4_000L, 6_000L)) {
            kotlinx.coroutines.delay(wait)
            val band = texture?.let(::letterbox) ?: continue
            if (smallest == null || band < smallest) { smallest = band; bandZoom = zoomFor(band) }
        }
    }
    val fade by animateFloatAsState(if (revealed) 1f else 0f, tween(if (background) 2_500 else 300), label = "aparición del video")
    val cropZoom by animateFloatAsState(bandZoom, tween(if (revealed) 900 else 0), label = "recorte de franjas")
    BoxWithConstraints(modifier.clipToBounds().then(tap), contentAlignment = Alignment.Center) {
        val wide = maxWidth / maxHeight > aspect
        // Cover (background) fills the area and crops; fit shows the whole frame.
        val coverByWidth = background == wide
        val width = if (coverByWidth) maxWidth else maxHeight * aspect
        val height = if (coverByWidth) maxWidth / aspect else maxHeight
        // In fit mode the crop never cuts the picture itself: it stops when the picture fills the width.
        val zoom = if (background) 1.06f * cropZoom else minOf(cropZoom, maxOf(1f, maxWidth / width))
        key(player) {
            AndroidView(
                factory = { viewContext ->
                    TextureView(viewContext).also { view ->
                        texture = view
                        player.setVideoTextureView(view)
                    }
                },
                modifier = Modifier.requiredSize(width * zoom, height * zoom).graphicsLayer { alpha = if (background) fade.coerceAtLeast(.01f) else fade }
            )
        }
        if (background) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .18f * fade)))
    }
}

/**
 * Reads a googlevideo link in 1 MB ranges, one request each, the way the songs are read: a single
 * open-ended response is paced by YouTube and stalls. A server that ignores the range (200) is
 * simply read to the end.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class BlockHttpDataSource(private val headers: Map<String, String>) : DataSource {
    private val unset = C.LENGTH_UNSET.toLong()
    private val upstream = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(8_000).setReadTimeoutMs(15_000)
        .setUserAgent(headers["User-Agent"]).createDataSource()
    private var uri: Uri? = null
    private var position = 0L
    private var end = unset            // Exclusive; unknown until the first response.
    private var blockLeft = 0L
    private var whole = false
    private var opened = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
    override fun getUri(): Uri? = uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        position = dataSpec.position
        end = if (dataSpec.length != unset) position + dataSpec.length else unset
        whole = false
        openBlock()
        return if (end != unset) end - position else unset
    }

    private fun openBlock() {
        if (opened) { upstream.close(); opened = false }
        var last = position + MusicEngine.BLOCK_BYTES - 1
        if (end != unset) last = minOf(last, end - 1)
        val requestHeaders = headers.filterKeys { it != "User-Agent" } + ("Range" to "bytes=$position-$last")
        upstream.open(DataSpec.Builder().setUri(uri!!).setHttpRequestHeaders(requestHeaders).build())
        opened = true
        val range = ContentRange.parse(upstream.responseHeaders)
        if (range == null) { whole = true; blockLeft = Long.MAX_VALUE; return }
        if (end == unset && range.total > 0) end = range.total
        blockLeft = range.length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (end != unset && position >= end) return C.RESULT_END_OF_INPUT
        if (blockLeft == 0L) openBlock()
        val count = upstream.read(buffer, offset, minOf(length.toLong(), blockLeft).toInt())
        if (count == C.RESULT_END_OF_INPUT) {
            // The block ended early: continue with the next one unless the whole file was served.
            if (whole || end == unset) return C.RESULT_END_OF_INPUT
            blockLeft = 0L
            return read(buffer, offset, length)
        }
        position += count
        if (!whole) blockLeft -= count
        return count
    }

    override fun close() {
        if (opened) { upstream.close(); opened = false }
    }
}

/**
 * Share of the frame's height taken by each black band (cinema-style clips encoded 16:9), or null
 * when this frame tells nothing (mostly dark). Read from a small copy of the current frame.
 */
private fun letterbox(view: TextureView): Float? {
    val bitmap = runCatching { view.getBitmap(64, 36) }.getOrNull() ?: return null
    try {
        fun rowDark(y: Int): Boolean {
            var sum = 0; var max = 0
            for (x in 0 until bitmap.width) {
                val c = bitmap.getPixel(x, y)
                val l = (android.graphics.Color.red(c) * 3 + android.graphics.Color.green(c) * 6 + android.graphics.Color.blue(c)) / 10
                sum += l; if (l > max) max = l
            }
            return sum / bitmap.width < 14 && max < 40
        }
        val h = bitmap.height
        if ((h / 2 - 2..h / 2 + 2).all(::rowDark)) return null
        var top = 0
        while (top < h / 3 && rowDark(top)) top++
        var bottom = 0
        while (bottom < h / 3 && rowDark(h - 1 - bottom)) bottom++
        return minOf(top, bottom).toFloat() / h
    } finally {
        bitmap.recycle()
    }
}

/** Zoom that pushes black bands of [band] (share of the height, each) out of the frame. */
private fun zoomFor(band: Float): Float = (1f / (1f - 2f * band)).coerceIn(1f, 1.6f)
