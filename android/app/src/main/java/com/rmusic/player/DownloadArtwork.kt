package com.rmusic.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.rmusic.player.data.Song
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.engine.NetworkMonitor
import com.rmusic.player.engine.NoConnectionException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal object DownloadArtwork {
    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_EDGE = 960
    private fun key(title: String, artist: String, album: String) = MessageDigest.getInstance("SHA-256")
        .digest("${title.trim()}|${artist.trim()}|${album.trim()}".toByteArray()).joinToString("") { "%02x".format(it) }
    private fun file(context: Context, title: String, artist: String, album: String) =
        File(context.filesDir, "download-artwork/${key(title, artist, album)}.jpg")
    fun cached(context: Context, title: String, artist: String, album: String): Uri? =
        file(context, title, artist, album).takeIf { it.isFile && it.length() > 0 }?.let(Uri::fromFile)

    fun coverUrl(track: JSONObject): String {
        val direct = track.optString("cover_url")
        if (direct.startsWith("https://")) return direct
        val images = track.opt("images")
        if (images is String && images.startsWith("https://")) return images
        if (images is JSONArray) for (i in 0 until images.length()) {
            val entry = images.opt(i)
            val url = if (entry is JSONObject) entry.optString("url") else entry?.toString().orEmpty()
            if (url.startsWith("https://")) return url
        }
        return ""
    }

    private fun fetch(url: String): ByteArray? {
        if (!url.startsWith("https://")) return null
        var next = URL(url)
        repeat(4) {
            if (next.protocol != "https") return null
            val connection = (next.openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000; readTimeout = 7000; instanceFollowRedirects = false
            }
            try {
                if (connection.responseCode in 300..399) {
                    next = URL(next, connection.getHeaderField("Location") ?: return null)
                } else {
                    if (connection.responseCode !in 200..299 || connection.contentLengthLong > MAX_BYTES) return null
                    val bytes = connection.inputStream.use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > MAX_BYTES) return null
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    return bytes
                }
            } finally { connection.disconnect() }
        }
        return null
    }

    private fun save(context: Context, track: JSONObject, bytes: ByteArray): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > MAX_EDGE) inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val destination = file(context, track.optString("name"), track.optString("artists"), track.optString("album_name"))
        destination.parentFile?.mkdirs()
        val temporary = File.createTempFile("cover-", ".jpg", destination.parentFile)
        try {
            temporary.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            if (!temporary.renameTo(destination) && !destination.isFile) return null
            return destination
        } finally { bitmap.recycle(); temporary.delete() }
    }

    fun prepare(context: Context, track: JSONObject, source: File?, fallbackUrl: String = ""): File? {
        val existing = file(context, track.optString("name"), track.optString("artists"), track.optString("album_name"))
        if (existing.isFile && existing.length() > 0) return existing
        val embedded = source?.let { runCatching {
            val retriever = MediaMetadataRetriever()
            try { retriever.setDataSource(it.absolutePath); retriever.embeddedPicture } finally { retriever.release() }
        }.getOrNull() }
        if (embedded != null) runCatching { save(context, track, embedded) }.getOrNull()?.let { return it }
        for (url in listOf(coverUrl(track), fallbackUrl).filter { it.isNotBlank() }.distinct()) {
            runCatching { fetch(url)?.let { save(context, track, it) } }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun normalized(text: String) = text.lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
    /**
     * The cover of a downloaded song: the one inside the file or, when [online], the catalog's. A
     * search that ends without one is repeated the next day; one that could not reach the catalog
     * throws [NoConnectionException] and does not count.
     */
    suspend fun recover(context: Context, song: Song, online: Boolean = true): Uri? {
        cached(context, song.title, song.artist, song.album)?.let { return it }
        val prefs = context.getSharedPreferences("artwork_attempts", Context.MODE_PRIVATE)
        val id = key(song.title, song.artist, song.album)
        if (System.currentTimeMillis() - prefs.getLong(id, 0) < 24 * 60 * 60 * 1000L) return null
        val track = JSONObject().put("name", song.title).put("artists", song.artist).put("album_name", song.album)
        val embedded = runCatching {
            val retriever = MediaMetadataRetriever()
            try { retriever.setDataSource(context, song.uri); retriever.embeddedPicture } finally { retriever.release() }
        }.getOrNull()
        if (embedded != null) runCatching { save(context, track, embedded) }.getOrNull()?.let { return Uri.fromFile(it) }
        currentCoroutineContext().ensureActive()
        if (!online) return null
        val matches = try { MusicEngine.search(context, "${song.title} ${song.artist}", "tracks", 10) }
            catch (error: NoConnectionException) { throw error }
            catch (_: Exception) { emptyList() }
        currentCoroutineContext().ensureActive()
        val candidate = matches.firstOrNull {
            DownloadSearch.kind(it) == "track" && normalized(it.optString("name")) == normalized(song.title) &&
                normalized(it.optString("artists")) == normalized(song.artist) &&
                (song.album == "Sin album" || normalized(it.optString("album_name")) == normalized(song.album)) && coverUrl(it).isNotBlank()
        }
        if (candidate != null) {
            track.put("cover_url", coverUrl(candidate))
            prepare(context, track, null)?.let { return Uri.fromFile(it) }
        }
        if (!NetworkMonitor.offline) prefs.edit().putLong(id, System.currentTimeMillis()).apply()
        return null
    }
}
