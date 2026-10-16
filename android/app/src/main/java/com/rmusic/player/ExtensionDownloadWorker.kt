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
import gobackend.Gobackend
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

/** Durable jobs survive UI recreation; partial files are never published as songs. */
class ExtensionDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val provider = inputData.getString("provider") ?: return@withContext Result.failure()
        val track = JSONObject(inputData.getString("track") ?: return@withContext Result.failure())
        val root = File(context.noBackupFilesDir, "extension-downloads/$id").apply { mkdirs() }
        var lastPercent = -1
        try {
            // Recheck queued work: the file may have arrived since it was requested.
            if (DownloadDuplicates.exists(context, track, DownloadDuplicates.library(context))) {
                return@withContext Result.success(workDataOf("status" to "Ya está en tu biblioteca", "percent" to 100))
            }
            ExtensionRuntime.initialize(context)
            val prefs = settingsPreferences(context)
            if (prefs.getBoolean("native_download_service", true)) setForeground(downloadForeground(track))
            check(ExtensionRuntime.installed(context).any { it.optString("id") == provider && it.optBoolean("enabled") }) { "El proveedor está desactivado o desinstalado" }
            setProgress(workDataOf("status" to "Descargando…"))
            val request = ExtensionRuntime.downloadRequest(provider, inputData.getString("source") ?: provider,
                track, inputData.getString("quality") ?: "best", root, id.toString())
                .put("use_fallback", prefs.getBoolean("download_fallback", true))
                .put("songlink_region", prefs.getString("songlink_region", "US") ?: "US")
            val result = coroutineScope {
                val download = async(Dispatchers.IO) { JSONObject(Gobackend.downloadWithExtensionsJSON(request.toString())) }
                val progress = launch {
                    while (isActive) {
                        val item = runCatching { JSONObject(Gobackend.getAllDownloadProgress()).optJSONObject("items")?.optJSONObject(id.toString()) }.getOrNull()
                        if (item != null) {
                            val total = item.optLong("bytes_total")
                            val ratio = item.optDouble("progress", 0.0)
                            val percent = if (total > 0 || ratio > 0.0) (ratio.coerceIn(0.0, 1.0) * 100).toInt().coerceAtMost(99) else -1
                            if (percent != lastPercent) {
                                lastPercent = percent
                                setProgress(workDataOf("status" to "Descargando…", "percent" to percent))
                            }
                        }
                        delay(1_500)
                    }
                }
                try { download.await() }
                catch (e: CancellationException) { Gobackend.cancelDownload(id.toString()); throw e }
                finally { progress.cancelAndJoin() }
            }
            check(result.optBoolean("success")) {
                if (result.optString("error_type") == "verification_required") "Verifica el proveedor y reintenta la descarga."
                else result.optString("error", "No se pudo descargar")
            }
            ensureActive()
            val source = File(result.getString("file_path")).canonicalFile
            check(source.toPath().startsWith(root.canonicalFile.toPath()) && source.isFile && source.length() > 0) { "El proveedor no entregó un archivo de audio válido" }
            lastPercent = 99
            setProgress(workDataOf("status" to "Preparando audio…", "percent" to 99))
            val descriptor = result.optJSONObject("decryption")
            val key = descriptor?.optString("key").orEmpty().ifBlank { result.optString("decryption_key") }
            val extension = descriptor?.optString("output_extension").orEmpty().trimStart('.').ifBlank {
                result.optString("actual_extension").trimStart('.').ifBlank { source.extension }
            }.lowercase().let { if (it in setOf("flac", "mp3", "m4a", "mp4", "opus", "ogg", "wav", "aac")) it else "m4a" }
            val output = File(root, "published.$extension")
            val cover = DownloadArtwork.prepare(context, track, source, result.optString("cover_url"))
            ensureActive()
            val args = mutableListOf("-y", "-v", "error", "-protocol_whitelist", "file,crypto,data")
            if (key.isNotEmpty()) {
                check(descriptor == null || descriptor.optString("strategy") == "ffmpeg.mov_key") { "Método de descifrado no reconocido" }
                val raw = key.removePrefix("0x")
                val hex = if (raw.matches(Regex("[a-fA-F0-9]+")) && raw.length % 2 == 0) raw else
                    android.util.Base64.decode(raw, android.util.Base64.DEFAULT).joinToString("") { "%02x".format(it) }
                args.addAll(listOf("-decryption_key", hex, "-f", "mov"))
            }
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
            Gobackend.cancelDownload(id.toString()); throw e
        } catch (e: Exception) {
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
            .setSmallIcon(R.drawable.ic_rmusic)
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
            "Álbum: ${track.optString("album_name")}\nProveedor: $provider\n" +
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

}
