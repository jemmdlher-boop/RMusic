package com.rmusic.player

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import com.rmusic.player.engine.MusicEngine
import com.rmusic.player.engine.NetworkMonitor
import com.rmusic.player.playback.OnlinePlaybackRecovery
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

/** Durable jobs survive UI recreation; partial files are never published as songs. */
class ExtensionDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        NetworkMonitor.start(context) // Android can start this job without opening the app.
        val provider = inputData.getString("provider") ?: return@withContext Result.failure()
        val track = JSONObject(inputData.getString("track") ?: return@withContext Result.failure())
        val root = File(context.noBackupFilesDir, "extension-downloads/$id").apply { mkdirs() }
        var lastPercent = -1
        try {
            // Recheck queued work: the file may have arrived since it was requested.
            if (DownloadDuplicates.exists(context, track, DownloadDuplicates.library(context))) {
                return@withContext Result.success(workDataOf("status" to "Ya está en tu biblioteca", "percent" to 100))
            }
            val prefs = settingsPreferences(context)
            if (prefs.getBoolean("native_download_service", true)) {
                // Android 12+ refuses it when the job starts again in the background, such as after
                // reconnecting; the song is then downloaded as an ordinary job.
                try { setForeground(downloadForeground(track)) }
                catch (e: CancellationException) { throw e }
                catch (e: IllegalStateException) { android.util.Log.i("RMusicDownload", "Descarga sin notificación: ${e.message}") }
            }
            setProgress(workDataOf("status" to "Descargando…"))
            // Songs saved before the album was known get it now, for the file's tags.
            if (track.optString("album_name").isBlank() || track.optString("artists").isBlank()) {
                runCatching { MusicEngine.findTrack(context, track.optString("name"), track.optString("artists")) }.getOrNull()
                    ?.takeIf { it.optString("id") == track.optString("id") }
                    ?.let { full -> listOf("artists", "album_name", "cover_url").forEach { if (track.optString(it).isBlank()) track.put(it, full.optString(it)) } }
            }
            val job = coroutineContext[Job]
            val downloaded = MusicEngine.download(context, track, inputData.getString("quality") ?: "opus", root,
                cancelled = { job?.isActive == false || isStopped }) { bytes, total ->
                val percent = if (total > 0) (bytes * 100 / total).toInt().coerceIn(0, 98) else -1
                if (percent != lastPercent) {
                    lastPercent = percent
                    runCatching { setProgressAsync(workDataOf("status" to "Descargando…", "percent" to percent)) }
                }
            }
            ensureActive()
            val source = downloaded.file.canonicalFile
            check(source.toPath().startsWith(root.canonicalFile.toPath()) && source.isFile && source.length() > 0) { "No se recibió un archivo de audio válido" }
            lastPercent = 99
            setProgress(workDataOf("status" to "Preparando audio…", "percent" to 99))
            val extension = downloaded.extension
            val output = File(root, "published.$extension")
            val cover = DownloadArtwork.prepare(context, track, source, track.optString("cover_url"))
            ensureActive()
            val args = mutableListOf("-y", "-v", "error", "-protocol_whitelist", "file,crypto,data")
            args.addAll(listOf("-i", source.absolutePath))
            val coverStart = args.size
            if (cover != null && extension in setOf("mp3", "flac", "m4a", "mp4")) {
                args.addAll(listOf("-i", cover.absolutePath, "-map", "1:v:0", "-c:v", "copy", "-disposition:v:0", "attached_pic",
                    "-metadata:s:v:0", "title=Album cover", "-metadata:s:v:0", "comment=Cover (front)"))
            }
            val coverEnd = args.size
            args.addAll(listOf("-map", "0:a:0", "-c:a", "copy", "-metadata", "title=${track.optString("name")}",
                "-metadata", "artist=${track.optString("artists")}", "-metadata", "album=${track.optString("album_name")}"))
            if (extension == "flac") args.addAll(listOf("-f", "flac"))
            args.add(output.absolutePath)
            suspend fun convert(arguments: List<String>) = suspendCancellableCoroutine<com.antonkarpenko.ffmpegkit.FFmpegSession> { continuation ->
                val running = FFmpegKit.executeWithArgumentsAsync(arguments.toTypedArray(), { completed ->
                    if (continuation.isActive) continuation.resumeWith(kotlin.Result.success(completed))
                })
                continuation.invokeOnCancellation { FFmpegKit.cancel(running.sessionId) }
            }
            var session = convert(args)
            if (!ReturnCode.isSuccess(session.returnCode) && coverEnd > coverStart) {
                ensureActive()
                // Keep the local artwork if the audio container rejects an attached picture.
                session = convert(args.take(coverStart) + args.drop(coverEnd))
            }
            ensureActive()
            check(ReturnCode.isSuccess(session.returnCode) && output.length() > 0) { "No se pudo preparar el audio descargado" }
            val probe = FFprobeKit.getMediaInformation(output.absolutePath).mediaInformation
            check(probe != null && probe.streams.any { it.type == "audio" }) { "El archivo no contiene una pista de audio" }
            val mime = when (extension) { "flac" -> "audio/flac"; "mp3" -> "audio/mpeg"; "ogg", "opus" -> "audio/ogg"; "wav" -> "audio/wav"; else -> "audio/mp4" }
            val title = track.optString("name").replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(80).ifBlank { "Canción" }
            val name = "$title-${id.toString().take(8)}.$extension"
            setProgress(workDataOf("status" to "Añadiendo a biblioteca…", "percent" to 99))
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, name); put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.TITLE, track.optString("name")); put(MediaStore.Audio.Media.ARTIST, track.optString("artists"))
                    put(MediaStore.Audio.Media.ALBUM, track.optString("album_name")); put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/RMusic"); put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: error("No se pudo guardar la canción")
                try {
                    resolver.openOutputStream(uri)?.use { sink -> output.inputStream().use { it.copyTo(sink) } } ?: error("No se pudo escribir el audio")
                    ensureActive()
                    check(resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) > 0)
                } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
            } else {
                val destination = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "RMusic/$name")
                destination.parentFile?.mkdirs()
                try { output.copyTo(destination); MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath), arrayOf(mime), null) }
                catch (e: Exception) { destination.delete(); throw e }
            }
            Result.success(workDataOf("status" to "Descargada", "percent" to 100))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The connection dropped: the job goes back to the queue, which waits for a network.
            if (runAttemptCount < MAX_RETRIES && (NetworkMonitor.offline || OnlinePlaybackRecovery.isConnectionFailure(e))) {
                return@withContext Result.retry()
            }
            if (settingsPreferences(context).getBoolean("export_failed_downloads", false)) {
                runCatching { exportFailure(track, provider) }
            }
            Result.failure(workDataOf("status" to (e.message?.take(500) ?: "No se pudo descargar"), "percent" to lastPercent))
        } finally {
            // Only this job's private staging directory is eligible for cleanup.
            if (root.canonicalFile.parentFile == File(context.noBackupFilesDir, "extension-downloads").canonicalFile) root.deleteRecursively()
        }
    }

    private fun downloadForeground(track: JSONObject): androidx.work.ForegroundInfo {
        val channel = "rmusic_downloads"
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            android.app.NotificationChannel(channel, "Descargas de música", android.app.NotificationManager.IMPORTANCE_LOW)
        )
        val notification = androidx.core.app.NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(R.drawable.ic_stat_rmusic)
            .setContentTitle("Descargando música")
            .setContentText(track.optString("name"))
            .setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancelar",
                androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        val notificationId = (id.hashCode() and 0x3fffffff) + 1000
        return if (Build.VERSION.SDK_INT >= 29) androidx.work.ForegroundInfo(notificationId, notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else androidx.work.ForegroundInfo(notificationId, notification)
    }

    private fun exportFailure(track: JSONObject, provider: String) {
        val name = "descarga-fallida-$id.txt"
        // Do not export provider errors: they can contain session URLs or credentials.
        val text = "RMusic — Descarga fallida\n" +
            "Canción: ${track.optString("name")}\nArtista: ${track.optString("artists")}\n" +
            "Álbum: ${track.optString("album_name")}\nOrigen: Spotify + YouTube Music\n" +
            "Fecha: ${java.util.Date()}\nNo se pudo completar la descarga. Puedes reintentar desde RMusic.\n"
        val resolver = applicationContext.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/RMusic")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("No se pudo exportar")
            try {
                resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("No se pudo escribir")
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) > 0)
            } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
        } else {
            val file = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "RMusic/$name")
            file.parentFile?.mkdirs()
            file.writeText(text, Charsets.UTF_8)
        }
    }

    private companion object { const val MAX_RETRIES = 8 }
}
