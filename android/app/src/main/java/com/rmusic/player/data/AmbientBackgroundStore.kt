package com.rmusic.player.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class AmbientBackground(val source: String, val accent: Int, val artwork: File?)

/** A small, durable copy independent of Coil's evictable artwork cache. */
internal object AmbientBackgroundStore {
    private const val PREFS = "rmusic_ambient_background"
    private const val DIRECTORY = "ambient_background"

    fun read(context: Context): AmbientBackground? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("accent")) return null
        val name = prefs.getString("artwork", null)
        val artwork = name?.takeIf { File(it).name == it }?.let {
            File(File(context.filesDir, DIRECTORY), it).takeIf(File::isFile)
        }
        return AmbientBackground(prefs.getString("source", "").orEmpty(),
            prefs.getInt("accent", 0xFF6D8DFF.toInt()), artwork)
    }

    suspend fun capture(context: Context, source: Uri): AmbientBackground? = withContext(Dispatchers.IO) {
        var pending: File? = null
        try {
            val appContext = context.applicationContext
            val request = ImageRequest.Builder(appContext).data(source)
                .allowHardware(false).size(256).build()
            val result = appContext.imageLoader.execute(request) as? SuccessResult
                ?: return@withContext null
            val bitmap = result.drawable.toBitmap(256, 256)
            val palette = Palette.from(bitmap).maximumColorCount(20).generate()
            val swatch = palette.dominantSwatch ?: palette.mutedSwatch
                ?: palette.vibrantSwatch ?: palette.darkVibrantSwatch
                ?: return@withContext null
            val hsv = FloatArray(3)
            Color.colorToHSV(swatch.rgb, hsv)
            val accent = if (hsv[1] < .18f) {
                val gray = (hsv[2].coerceIn(.65f, .80f) * 255).toInt()
                Color.rgb(gray, gray, gray)
            } else {
                hsv[1] = hsv[1].coerceAtLeast(.30f)
                hsv[2] = hsv[2].coerceIn(.72f, .92f)
                Color.HSVToColor(hsv)
            }
            val directory = File(appContext.filesDir, DIRECTORY)
            if (!directory.isDirectory && !directory.mkdirs()) return@withContext null
            val file = File(directory, "${UUID.randomUUID()}.png")
            pending = file
            // Save pixels, not the source URI: online links and cache entries can expire.
            file.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    throw IOException("Could not save ambient artwork")
            }
            currentCoroutineContext().ensureActive()
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val previous = prefs.getString("artwork", null)
            if (!prefs.edit().putString("source", source.toString())
                    .putInt("accent", accent).putString("artwork", file.name).commit()) {
                return@withContext null
            }
            pending = null
            // Retain the image currently on screen until its replacement is saved.
            previous?.takeIf { File(it).name == it && it != file.name }?.let { File(directory, it).delete() }
            AmbientBackground(source.toString(), accent, file)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing cover or a full disk must not clear the last good background.
            null
        } finally {
            pending?.delete()
        }
    }
}
