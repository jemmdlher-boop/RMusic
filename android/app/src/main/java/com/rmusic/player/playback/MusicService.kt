package com.rmusic.player.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicService : MediaSessionService() {
    private companion object {
        const val LOG_TAG = "RMusicOnline"
        // A song that is skipped within this time is not worth resolving the next one for.
        const val PREFETCH_DELAY_MS = 1_200L
    }
    private var session: MediaSession? = null
    /** Keeps the "Letra" home screen widget on the line that is sung. */
    private var lyricsFeed: com.rmusic.player.widget.LyricsFeed? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    override fun onCreate() {
        super.onCreate()
        // The playback notification shows RMusic's own icon in the status bar.
        setMediaNotificationProvider(androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build()
            .apply { setSmallIcon(com.rmusic.player.R.drawable.ic_stat_rmusic) })
        // A media button, Android Auto or a restored queue can start the service without the
        // activity. The engine starts on its own thread while the player is built below.
        com.rmusic.player.engine.MusicEngine.warmUp(applicationContext)
        val dataSource = androidx.media3.datasource.ResolvingDataSource.Factory(
            androidx.media3.datasource.DefaultDataSource.Factory(this, androidx.media3.datasource.DataSource.Factory { ExtensionHttpDataSource() })
        ) { spec ->
            OnlineQueue.resolve(this, spec)
        }
        val player = ExoPlayer.Builder(this)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSource))
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    // Keep only a short in-memory reserve. OnlineTrackCache owns
                    // the larger adaptive disk reserve (12–90 seconds), so this avoids
                    // a fixed three-minute memory buffer delaying seeks and transitions.
                    .setTargetBufferBytes(2 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .setBufferDurationsMs(
                        5_000,
                        30_000,
                        250,    // the progressive cache already has its startup reserve
                        3_000   // resume only after a compact recovery reserve
                    )
                    .build()
            )
            .build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            setHandleAudioBecomingNoisy(true)
        }
        player.addListener(object : androidx.media3.common.Player.Listener {
            private var currentId: String? = null
            private var attempts = 0
            private val prefetchUpcoming = Runnable {
                // The queue may have changed during the delay, so ask the player what plays next now.
                runCatching {
                    val next = player.nextMediaItemIndex
                    if (next != C.INDEX_UNSET) {
                        OnlineQueue.prefetchUpcoming(this@MusicService, player.getMediaItemAt(next).localConfiguration?.uri)
                    }
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) = publishWidget()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = publishWidget()
            override fun onIsPlayingChanged(isPlaying: Boolean) { lyricsFeed?.onPlaying() }

            override fun onMediaItemTransition(item: androidx.media3.common.MediaItem?, reason: Int) {
                publishWidget()
                lyricsFeed?.onSong()
                if (item?.mediaId != currentId) {
                    currentId = item?.mediaId
                    attempts = 0
                    OnlineQueue.clearRecovery()
                }
                // Resolve the following song while this one plays, so an automatic advance or a skip
                // finds it ready. The short delay keeps rapid skipping from resolving songs nobody hears.
                mainHandler.removeCallbacks(prefetchUpcoming)
                mainHandler.postDelayed(prefetchUpcoming, PREFETCH_DELAY_MS)
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val item = player.currentMediaItem ?: return
                val uri = item.localConfiguration?.uri ?: return
                Log.e(LOG_TAG, "Media3 falló en ${player.currentPosition} ms; uri=$uri", error)
                if (uri.scheme != "rmusic-online" || attempts >= 3 || !player.playWhenReady) return
                attempts++
                // A decoder, range, or connection error can leave a completed-looking
                // temporary file behind. Never retry that same cache entry: discard it,
                // advance the provider candidate, and resolve a fresh stream.
                OnlineQueue.discard(this@MusicService, uri)
                OnlineQueue.reject(uri)
                retry(item, player.currentPosition)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state != androidx.media3.common.Player.STATE_ENDED || !player.playWhenReady || attempts >= 3) return
                val item = player.currentMediaItem ?: return
                val uri = item.localConfiguration?.uri ?: return
                val expected = item.mediaMetadata.extras?.getLong("rmusic_duration") ?: 0L
                val position = player.currentPosition.coerceAtLeast(0L)
                if (uri.scheme != "rmusic-online" || !OnlinePlaybackRecovery.endedTooEarly(expected, position)) return

                // A provider can report a single HTTP block as a complete file.
                // Delete that false cache entry and retry from the same timestamp.
                attempts++
                OnlineQueue.discard(this@MusicService, uri)
                OnlineQueue.reject(uri)
                retry(item, position)
            }

            private fun retry(item: androidx.media3.common.MediaItem, position: Long) {
                val index = player.currentMediaItemIndex
                // A different URI makes Media3 build a new source and extractor. Reusing the old one
                // keeps the previous file's index, and another format read with it is "malformed".
                val uri = item.localConfiguration?.uri ?: return
                val fresh = uri.buildUpon().clearQuery().apply {
                    uri.queryParameterNames.filter { it != "rmusic_retry" }.forEach { name ->
                        uri.getQueryParameters(name).forEach { appendQueryParameter(name, it) }
                    }
                    appendQueryParameter("rmusic_retry", attempts.toString())
                }.build()
                player.replaceMediaItem(index, item.buildUpon().setUri(fresh).build())
                player.seekTo(index, position)
                player.prepare()
                player.play()
            }
        })
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val sessionBuilder = MediaSession.Builder(this, player)
        if (launchIntent != null) {
            sessionBuilder.setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        session = sessionBuilder.build()
        lyricsFeed = com.rmusic.player.widget.LyricsFeed(this, player)
        publishWidget()
    }

    /** Home screen widgets show the current song and play state (see widget/MusicWidgets.kt). */
    private fun publishWidget(active: Boolean = true) {
        val player = session?.player ?: return
        val metadata = player.mediaMetadata
        com.rmusic.player.widget.MusicWidgets.publish(this, metadata.title?.toString().orEmpty(),
            metadata.artist?.toString().orEmpty(), metadata.artworkUri,
            playing = active && player.playWhenReady, active = active && player.mediaItemCount > 0)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * The app was swiped away from the recent apps. With "Detener al cerrar la app" (on by default)
     * the music stops until RMusic is opened again; otherwise it keeps playing in the background.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player ?: return stopSelf()
        val stopOnClose = com.rmusic.player.settingsPreferences(this).getBoolean("stop_on_close", true)
        if (stopOnClose || player.mediaItemCount == 0 || !player.playWhenReady) {
            player.pause()
            stopSelf()
        }
    }

    override fun onDestroy() {
        // The widgets keep the last song but their buttons now open the app.
        runCatching { publishWidget(active = false) }
        lyricsFeed?.stop()
        mainHandler.removeCallbacksAndMessages(null)
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
