package com.rmusic.player.connect

import android.content.Context
import android.net.Uri
import android.util.Log
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFmpegKitConfig
import com.antonkarpenko.ffmpegkit.ReturnCode
import com.rmusic.player.data.Song
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Songs stored on the phone, served to the Roku TV over the home Wi-Fi by RMusic's local server
 * (no outside server). Roku plays MP3, FLAC and WAV files as they are; anything else (Opus,
 * Ogg, WebM, M4A...) is turned once into an AAC file with its index at the start (`faststart`),
 * which every Roku plays, and kept in the cache. Responses honour `Range`, so the TV can seek.
 */
internal object TvMedia {
    private const val TAG = "RMusicTvMedia"
    private val NATIVE = mapOf("mp3" to "audio/mpeg", "flac" to "audio/flac", "wav" to "audio/wav")
    private val locks = ConcurrentHashMap<Long, Any>()

    private fun directory(context: Context) = File(context.cacheDir, "tv-media").apply { mkdirs() }

    /** "mp3", "flac", "wav" when the TV can play the file directly, otherwise null. */
    fun nativeFormat(context: Context, song: Song): String? {
        val type = runCatching { context.contentResolver.getType(song.uri) }.getOrNull().orEmpty().lowercase()
        val name = song.uri.lastPathSegment.orEmpty().lowercase()
        return when {
            type == "audio/mpeg" || type == "audio/mp3" || name.endsWith(".mp3") -> "mp3"
            type.contains("flac") || name.endsWith(".flac") -> "flac"
            type.contains("wav") || name.endsWith(".wav") -> "wav"
            else -> null
        }
    }

    /** The format the TV receives for [song]. */
    fun format(context: Context, song: Song): String = nativeFormat(context, song) ?: "m4a"

    /**
     * The AAC copy of a song the TV cannot play as it is, made on first use (a few seconds for a
     * whole song). AAC inside M4A is only re-packed; other codecs are encoded at 256 kbit/s.
     */
    fun converted(context: Context, song: Song): File? {
        val target = File(directory(context), "${song.id}.m4a")
        if (target.isFile && target.length() > 0) return target
        synchronized(locks.getOrPut(song.id) { Any() }) {
            if (target.isFile && target.length() > 0) return target
            val input = runCatching { FFmpegKitConfig.getSafParameterForRead(context, song.uri) }.getOrNull() ?: song.uri.toString()
            val partial = File(directory(context), "${song.id}.part.m4a")
            for (codec in listOf(listOf("-c:a", "copy"), listOf("-c:a", "aac", "-b:a", "256k"))) {
                partial.delete()
                val args = listOf("-y", "-v", "error", "-i", input, "-vn", "-map", "0:a:0") + codec +
                    listOf("-movflags", "+faststart", "-f", "mp4", partial.absolutePath)
                val session = FFmpegKit.executeWithArguments(args.toTypedArray())
                if (ReturnCode.isSuccess(session.returnCode) && partial.length() > 0) {
                    partial.renameTo(target)
                    trim(context)
                    return target
                }
            }
            Log.w(TAG, "No se pudo convertir \"${song.title}\" para la TV")
            partial.delete()
            return null
        }
    }

    /** Keeps the converted copies under about 600 MB, the oldest go first. */
    private fun trim(context: Context) {
        val files = directory(context).listFiles().orEmpty().filter { it.name.endsWith(".m4a") && !it.name.contains(".part") }
            .sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total < 600L * 1024 * 1024) break
            total -= file.length(); file.delete()
        }
    }

    /** Writes [song]'s audio as an HTTP response, honouring `Range: bytes=a-b`. */
    fun serve(context: Context, song: Song, method: String, range: String?, out: OutputStream) {
        val native = nativeFormat(context, song)
        val file = if (native == null) converted(context, song) ?: return status(out, 500, "No se pudo preparar la canción") else null
        val type = if (native != null) NATIVE.getValue(native) else "audio/mp4"
        val length: Long
        val open: (Long) -> InputStream
        if (file != null) {
            length = file.length()
            open = { start -> file.inputStream().also { it.skipFully(start) } }
        } else {
            val descriptor = context.contentResolver.openAssetFileDescriptor(song.uri, "r") ?: return status(out, 404, "Archivo no disponible")
            length = descriptor.length.takeIf { it > 0 } ?: descriptor.parcelFileDescriptor.statSize
            descriptor.close()
            open = { start ->
                val stream = context.contentResolver.openAssetFileDescriptor(song.uri, "r")!!.createInputStream()
                stream.channel.position(start); stream
            }
        }
        var start = 0L
        var end = length - 1
        val match = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
        if (match != null) {
            val (from, to) = match.destructured
            if (from.isNotEmpty()) { start = from.toLong(); if (to.isNotEmpty()) end = minOf(to.toLong(), length - 1) }
            else if (to.isNotEmpty()) start = (length - to.toLong()).coerceAtLeast(0)
            if (start >= length) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$length\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
        }
        val partial = match != null
        val header = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: $type\r\nAccept-Ranges: bytes\r\nContent-Length: ${end - start + 1}\r\n")
            if (partial) append("Content-Range: bytes $start-$end/$length\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray())
        if (method == "HEAD") return out.flush()
        open(start).use { input ->
            val buffer = ByteArray(64 * 1024)
            var left = end - start + 1
            while (left > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (count < 0) break
                out.write(buffer, 0, count)
                left -= count
            }
        }
        out.flush()
    }

    /** The song's cover as stored on the phone (embedded art or the one RMusic saved). */
    fun serveCover(context: Context, song: Song, out: OutputStream) {
        val bytes = runCatching { context.contentResolver.openInputStream(song.artworkUri)?.use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) return status(out, 404, "Sin portada")
        out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun status(out: OutputStream, code: Int, text: String) {
        val body = text.toByteArray()
        out.write("HTTP/1.1 $code Error\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
    }

    private fun InputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) { val skipped = skip(left); if (skipped <= 0) break; left -= skipped }
    }

    /** Whether [uri] belongs to a file on the phone (not an online stream). */
    fun isLocal(uri: Uri) = uri.scheme == "content" || uri.scheme == "file"
}
