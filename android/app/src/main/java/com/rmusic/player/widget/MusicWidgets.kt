package com.rmusic.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.rmusic.player.R
import com.rmusic.player.playback.MusicService
import java.io.File
import java.util.concurrent.Executors

/** Home screen widget "Reproduciendo": cover, song and previous / play-pause / next, resizable. */
class NowPlayingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = MusicWidgets.render(context)
    // Resized: the layout for the new size (before Android 12, which picks it by itself).
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) =
        MusicWidgets.render(context)
}

/** Home screen widget "Portada": the cover large, the song and a play button, resizable. */
class CoverWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = MusicWidgets.render(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) =
        MusicWidgets.render(context)
}

/**
 * Keeps RMusic's home screen widgets showing what plays. The player service calls [publish] on
 * every change; the state and the cover are kept on the phone, so a widget added later (or after
 * a restart) shows the last song at once. Buttons send media keys to the player service, the
 * same way the playback notification does; with no player running they open the app instead.
 */
internal object MusicWidgets {
    private const val TAG = "RMusicWidget"
    private const val PREFS = "rmusic_widget"
    private const val ART_SIZE = 360
    private val loader = Executors.newSingleThreadExecutor { Thread(it, "RMusicWidgetArt").apply { isDaemon = true } }

    /** Called by the player service (main thread) whenever the song or the play state changes. */
    fun publish(context: Context, title: String, artist: String, artwork: Uri?, playing: Boolean, active: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", title).putString("artist", artist).putBoolean("playing", playing)
            .putBoolean("active", active).putString("art_wanted", artwork?.toString().orEmpty()).apply()
        if (hasWidgets(app)) render(app)
    }

    @Volatile private var loadingArt: String? = null

    /**
     * Fetches the cover the saved song wants when the one on the phone belongs to another song
     * (also when a widget is added later). Until it arrives the widget shows the app icon.
     */
    private fun ensureArt(app: Context) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wanted = prefs.getString("art_wanted", "").orEmpty()
        val complete = wanted.isBlank() || backdropFile(app).isFile || !artFile(app).isFile
        if ((wanted == prefs.getString("art_uri", null) && complete) || wanted == loadingArt) return
        loadingArt = wanted
        artFile(app).delete()
        backdropFile(app).delete()
        loader.execute {
            val bitmap = runCatching { if (wanted.isBlank()) null else loadArt(app, Uri.parse(wanted)) }
                .onFailure { Log.i(TAG, "Portada no disponible: ${it.message}") }.getOrNull()
            // A newer song may have asked for its own cover meanwhile.
            if (prefs.getString("art_wanted", "") == wanted) {
                val file = artFile(app)
                var accent = 0
                if (bitmap != null) {
                    file.parentFile?.mkdirs()
                    runCatching { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                    runCatching { backdropFile(app).outputStream().use { backdrop(bitmap).compress(Bitmap.CompressFormat.JPEG, 88, it) } }
                    accent = runCatching { accentOf(bitmap) }.getOrDefault(0)
                }
                prefs.edit().putString("art_uri", wanted).putInt("accent", accent).apply()
            }
            loadingArt = null
            render(app)
        }
    }

    /** The cover that could not be downloaded without a connection is asked for again. */
    fun connectionRestored(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val online = prefs.getString("art_wanted", "").orEmpty().startsWith("http")
        if (!online || artFile(app).isFile) return
        prefs.edit().remove("art_uri").apply()
        if (hasWidgets(app)) render(app)
    }

    /** Redraws every RMusic widget from the saved state. */
    fun render(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        ensureArt(app)
        val active = prefs.getBoolean("active", false)
        val playing = active && prefs.getBoolean("playing", false)
        // With no player running the last song stays on screen; a tap opens the app to continue it.
        val saved = prefs.getString("title", null)?.takeIf { it.isNotBlank() }
        val title = saved ?: "RMusic"
        val artist = if (saved == null) "Toca para abrir" else prefs.getString("artist", "").orEmpty()
        val cover = artFile(app).takeIf { it.isFile }?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
        val backdrop = backdropFile(app).takeIf { it.isFile }?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
        val accent = prefs.getInt("accent", 0).takeIf { it != 0 } ?: 0xFF7FE6FF.toInt()
        val status = when { playing -> "REPRODUCIENDO"; active -> "EN PAUSA"; saved != null -> "ÚLTIMA CANCIÓN"; else -> "RMUSIC" }
        val open = openApp(app)
        val nowPlayingLayouts = setOf(R.layout.widget_now_playing, R.layout.widget_now_playing_small,
            R.layout.widget_now_playing_row, R.layout.widget_now_playing_large)
        val roundedCover = cover?.let(::rounded)
        // The same content on every layout; actions on views a layout lacks are simply skipped.
        fun build(layout: Int): RemoteViews = RemoteViews(app.packageName, layout).apply {
            val nowPlaying = layout in nowPlayingLayouts
            setTextViewText(R.id.widget_title, title)
            setTextViewText(R.id.widget_artist, artist)
            if (cover != null) setImageViewBitmap(R.id.widget_cover, if (nowPlaying) roundedCover else cover)
            else setImageViewResource(R.id.widget_cover, R.drawable.ic_launcher_foreground)
            setImageViewResource(R.id.widget_play, if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
            setContentDescription(R.id.widget_play, if (playing) "Pausar" else "Reproducir")
            // The equalizer animates by itself on the home screen while the song plays.
            setViewVisibility(R.id.widget_equalizer, if (playing) android.view.View.VISIBLE else android.view.View.GONE)
            if (nowPlaying) {
                setTextViewText(R.id.widget_status, status)
                setTextColor(R.id.widget_status, accent)
                if (backdrop != null) setImageViewBitmap(R.id.widget_backdrop, backdrop)
                else setImageViewResource(R.id.widget_backdrop, android.R.color.transparent)
            } else {
                setViewVisibility(R.id.widget_badge, if (playing) android.view.View.VISIBLE else android.view.View.GONE)
                setTextViewText(R.id.widget_status, "SONANDO")
            }
            setOnClickPendingIntent(R.id.widget_root, open)
            setOnClickPendingIntent(R.id.widget_cover, open)
            setOnClickPendingIntent(R.id.widget_play,
                if (!active) open else mediaKey(app, if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY))
            setOnClickPendingIntent(R.id.widget_previous, if (active) mediaKey(app, KeyEvent.KEYCODE_MEDIA_PREVIOUS) else open)
            setOnClickPendingIntent(R.id.widget_next, if (active) mediaKey(app, KeyEvent.KEYCODE_MEDIA_NEXT) else open)
        }
        LyricsWidgets.render(app, manager, playing, title, artist, accent, backdrop, open)
        for ((provider, sizes) in listOf(NowPlayingWidget::class.java to NOW_PLAYING_SIZES, CoverWidget::class.java to COVER_SIZES)) {
            val ids = manager.getAppWidgetIds(ComponentName(app, provider))
            if (ids.isEmpty()) continue
            if (Build.VERSION.SDK_INT >= 31) {
                // Android picks the layout that fits each widget's size, also while it is resized.
                val views = RemoteViews(sizes.associate { (size, layout) -> android.util.SizeF(size.first, size.second) to build(layout) })
                manager.updateAppWidget(ids, views)
            } else for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).toFloat()
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).toFloat()
                val layout = sizes.lastOrNull { (size, _) -> width >= size.first && height >= size.second }?.second ?: sizes.first().second
                manager.updateAppWidget(id, build(layout))
            }
        }
    }

    /** Smallest size (dp) each layout needs, from the smallest up. */
    private val NOW_PLAYING_SIZES = listOf(
        (100f to 40f) to R.layout.widget_now_playing_small,   // 2×1
        (220f to 40f) to R.layout.widget_now_playing_row,     // 4×1
        (220f to 100f) to R.layout.widget_now_playing,        // 4×2
        (220f to 230f) to R.layout.widget_now_playing_large)  // 4×3 and up
    private val COVER_SIZES = listOf(
        (40f to 40f) to R.layout.widget_cover_small,          // 1×1
        (100f to 100f) to R.layout.widget_cover)              // 2×2 and up

    private fun hasWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        return listOf(NowPlayingWidget::class.java, CoverWidget::class.java, LyricsWidget::class.java)
            .any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
    }

    private fun artFile(context: Context) = File(context.cacheDir, "widget/cover.png")
    private fun backdropFile(context: Context) = File(context.cacheDir, "widget/backdrop-v3.jpg")

    /**
     * The widget's background, like the app's player: the cover blurred (shrunk to a few pixels and
     * enlarged smoothly), darkened toward the text so it always reads, with rounded corners.
     */
    private fun backdrop(cover: Bitmap): Bitmap {
        val width = 320; val height = 160
        // The middle band of the square cover, 2:1 like the widget.
        val band = Bitmap.createBitmap(cover, 0, cover.height / 4, cover.width, cover.height / 2)
        val tiny = Bitmap.createScaledBitmap(band, 16, 8, true)
        val soft = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(tiny, 64, 32, true), width, height, true)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // Square corners: the widget's own rounded outline clips it, so both curves always match
        // (rounding it here too left the dark frame showing in the corners).
        canvas.drawBitmap(soft, 0f, 0f, paint)
        paint.shader = android.graphics.LinearGradient(0f, 0f, width.toFloat(), 0f,
            intArrayOf(0x66000000, 0xB3070611.toInt(), 0xE6070611.toInt()), floatArrayOf(0f, .45f, 1f), android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        return output
    }

    /** A bright, readable colour of the cover for the status line (like the app's dynamic colour). */
    private fun accentOf(cover: Bitmap): Int {
        val palette = androidx.palette.graphics.Palette.from(cover).maximumColorCount(16).generate()
        val swatch = palette.lightVibrantSwatch ?: palette.vibrantSwatch ?: palette.lightMutedSwatch ?: return 0
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(swatch.rgb, hsv)
        hsv[1] = hsv[1].coerceIn(.35f, .8f); hsv[2] = hsv[2].coerceAtLeast(.88f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    private fun loadArt(context: Context, uri: Uri): Bitmap? {
        val request = ImageRequest.Builder(context).data(com.rmusic.player.spotifyRendition(uri, ART_SIZE))
            .size(ART_SIZE).allowHardware(false).build()
        val result = kotlinx.coroutines.runBlocking { context.imageLoader.execute(request) } as? SuccessResult ?: return null
        return result.drawable.toBitmap(ART_SIZE, ART_SIZE)
    }

    /** The cover with rounded corners, matching the cards of the app. */
    private fun rounded(source: Bitmap): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = source.width * .12f
        canvas.drawRoundRect(RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()), radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    private fun openApp(context: Context): PendingIntent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent().setClassName(context, "com.rmusic.player.MainActivity")
        return PendingIntent.getActivity(context, 0, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** A media key for the player service; "play" may have to start it in the foreground. */
    private fun mediaKey(context: Context, keyCode: Int): PendingIntent {
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(ComponentName(context, MusicService::class.java))
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && Build.VERSION.SDK_INT >= 26)
            PendingIntent.getForegroundService(context, keyCode, intent, flags)
        else PendingIntent.getService(context, keyCode, intent, flags)
    }
}
