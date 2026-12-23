package com.rmusic.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.SizeF
import android.widget.RemoteViews
import androidx.media3.common.Player
import com.rmusic.player.R
import com.rmusic.player.data.Lyrics
import com.rmusic.player.data.LyricsCache
import com.rmusic.player.data.LyricsRepository
import com.rmusic.player.data.Song
import java.util.concurrent.Executors

/** Home screen widget "Letra": the line of the song that plays, in step with the music. */
class LyricsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = MusicWidgets.render(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) =
        MusicWidgets.render(context)
}

/**
 * Feeds the "Letra" widget from the player service, so it follows the song even with the app
 * closed: loads each song's lyrics (saved on the phone, or from LRCLIB like the app), and while
 * the music plays checks the position a few times a second; when the line changes it saves the
 * previous / current / next lines and redraws the widgets. Does nothing without a "Letra" widget.
 */
internal class LyricsFeed(private val context: Context, private val player: Player) {
    private val handler = Handler(Looper.getMainLooper())
    private val cache = LyricsCache(context)
    private var songId: Long? = null
    private var lyrics: Lyrics? = null
    private var index = Int.MIN_VALUE
    private var widgetsCheckedAt = 0L
    private var hasWidget = false
    private val ticker = object : Runnable {
        override fun run() {
            // A "Letra" widget added while the music plays is noticed within a few seconds.
            if (SystemClockNow() - widgetsCheckedAt > 4_000) {
                widgetsCheckedAt = SystemClockNow()
                val present = LyricsWidgets.present(context)
                if (present && !hasWidget) { hasWidget = true; songId = null; onSong() }
                hasWidget = present
            }
            if (hasWidget) tick()
            if (player.isPlaying) handler.postDelayed(this, 250)
        }
    }

    /** The song changed: its lyrics, from the phone first. */
    fun onSong() {
        hasWidget = LyricsWidgets.present(context)
        if (!hasWidget) return
        val id = player.currentMediaItem?.mediaId?.toLongOrNull()
        if (id == songId) return
        songId = id; lyrics = null; index = Int.MIN_VALUE
        if (id == null) return show(LyricsWidgets.Lines(note = "Reproduce una canción para ver su letra"))
        val saved = cache.load(id)
        if (saved != null && (saved.lines.isNotEmpty() || saved.plain.isNotBlank())) apply(saved)
        else {
            show(LyricsWidgets.Lines(note = "Buscando letra…"))
            val metadata = player.mediaMetadata
            val duration = metadata.extras?.getLong("rmusic_duration")?.takeIf { it > 0 } ?: player.duration.coerceAtLeast(0)
            val song = Song(id, metadata.title?.toString().orEmpty(), metadata.artist?.toString().orEmpty(),
                metadata.albumTitle?.toString().orEmpty(), duration = duration, dateAdded = 0, uri = Uri.EMPTY, artworkUri = Uri.EMPTY)
            val automatic = com.rmusic.player.settingsPreferences(context).getBoolean("automatic_lyrics", true)
            if (!automatic || song.title.isBlank()) return show(LyricsWidgets.Lines(note = "Sin letra para esta canción"))
            loader.execute {
                val found = runCatching { LyricsRepository.findOnline(song) }.getOrNull()
                if (found != null && (found.lines.isNotEmpty() || found.plain.isNotBlank())) cache.save(id, found)
                handler.post { if (songId == id) apply(found ?: Lyrics()) }
            }
        }
    }

    /** Lyrics that could not be looked for without a connection are looked for now. */
    fun connectionRestored() {
        if (lyrics?.unreachable != true) return
        songId = null
        onSong()
    }

    /** Play / pause: the ticker runs only while the music plays. */
    fun onPlaying() {
        handler.removeCallbacks(ticker)
        widgetsCheckedAt = 0L
        if (player.isPlaying) handler.post(ticker)
        // Paused: the equalizer stops on the widget.
        else if (hasWidget) MusicWidgets.render(context)
    }

    fun stop() = handler.removeCallbacks(ticker)

    private fun apply(found: Lyrics) {
        lyrics = found
        index = Int.MIN_VALUE
        when {
            found.lines.isNotEmpty() -> tick()
            found.plain.isNotBlank() -> {
                val lines = found.plain.lines().map { it.trim() }.filter { it.isNotEmpty() }
                show(LyricsWidgets.Lines(current = lines.take(2).joinToString("\n"), next = lines.getOrNull(2).orEmpty(),
                    note = "Letra sin sincronizar"))
            }
            else -> show(LyricsWidgets.Lines(note = if (found.unreachable) "Letra pendiente de conexión" else "Sin letra para esta canción"))
        }
    }

    private fun tick() {
        val lines = lyrics?.lines?.takeIf { it.isNotEmpty() } ?: return
        // A little ahead, so the line is on screen as it is sung.
        val position = player.currentPosition + 200
        val now = lines.indexOfLast { it.timeMs <= position }
        if (now == index) return
        index = now
        if (now < 0) return show(LyricsWidgets.Lines(current = "♪", next = lines.first().text, index = now))
        show(LyricsWidgets.Lines(previous = lines.getOrNull(now - 1)?.text.orEmpty(), current = lines[now].text,
            next = lines.getOrNull(now + 1)?.text.orEmpty(), index = now))
    }

    private fun show(lines: LyricsWidgets.Lines) {
        LyricsWidgets.save(context, lines)
        MusicWidgets.render(context)
    }

    @Suppress("FunctionName") private fun SystemClockNow() = android.os.SystemClock.elapsedRealtime()

    private companion object { val loader = Executors.newSingleThreadExecutor { Thread(it, "RMusicLyricsWidget").apply { isDaemon = true } } }
}

/** State and drawing of the "Letra" widgets. */
internal object LyricsWidgets {
    private const val PREFS = "rmusic_widget"

    data class Lines(val previous: String = "", val current: String = "", val next: String = "", val note: String = "", val index: Int = 0)

    fun present(context: Context): Boolean = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, LyricsWidget::class.java)).isNotEmpty()

    fun save(context: Context, lines: Lines) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("lyric_previous", lines.previous).putString("lyric_current", lines.current)
            .putString("lyric_next", lines.next).putString("lyric_note", lines.note).putInt("lyric_index", lines.index).apply()
    }

    private val SIZES = listOf(
        (180f to 40f) to R.layout.widget_lyrics_row,   // 4×1
        (180f to 100f) to R.layout.widget_lyrics)      // 4×2 and up

    fun render(context: Context, manager: AppWidgetManager, playing: Boolean, title: String, artist: String,
               accent: Int, backdrop: Bitmap?, open: PendingIntent) {
        val ids = manager.getAppWidgetIds(ComponentName(context, LyricsWidget::class.java))
        if (ids.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val note = prefs.getString("lyric_note", "").orEmpty()
        val current = prefs.getString("lyric_current", "").orEmpty().ifBlank { note.ifBlank { "La letra aparecerá aquí" } }
        val index = prefs.getInt("lyric_index", 0)
        val song = if (title == "RMusic") "RMusic · Letra" else listOf(title, artist).filter { it.isNotBlank() }.joinToString(" · ")
        fun build(layout: Int) = RemoteViews(context.packageName, layout).apply {
            setTextViewText(R.id.widget_song, if (note.isNotBlank() && prefs.getString("lyric_current", "").orEmpty().isNotBlank()) "$song · $note" else song)
            setTextColor(R.id.widget_song, accent)
            setViewVisibility(R.id.widget_equalizer, if (playing) android.view.View.VISIBLE else android.view.View.GONE)
            setTextViewText(R.id.widget_lyric_previous, prefs.getString("lyric_previous", "").orEmpty())
            setTextViewText(R.id.widget_lyric_next, prefs.getString("lyric_next", "").orEmpty())
            // Two slots that take turns: the new line slides in while the last one slides out.
            val slot = if (index % 2 == 0) 0 else 1
            setTextViewText(if (slot == 0) R.id.widget_lyric_a else R.id.widget_lyric_b, current)
            setTextViewText(if (slot == 0) R.id.widget_lyric_b else R.id.widget_lyric_a, prefs.getString("lyric_previous", "").orEmpty())
            setDisplayedChild(R.id.widget_lyric_flipper, slot)
            if (backdrop != null) setImageViewBitmap(R.id.widget_backdrop, backdrop)
            else setImageViewResource(R.id.widget_backdrop, android.R.color.transparent)
            setOnClickPendingIntent(R.id.widget_root, open)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            manager.updateAppWidget(ids, RemoteViews(SIZES.associate { (size, layout) -> SizeF(size.first, size.second) to build(layout) }))
        } else for (id in ids) {
            val options = manager.getAppWidgetOptions(id)
            val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).toFloat()
            manager.updateAppWidget(id, build(if (height >= 100f) R.layout.widget_lyrics else R.layout.widget_lyrics_row))
        }
    }
}
