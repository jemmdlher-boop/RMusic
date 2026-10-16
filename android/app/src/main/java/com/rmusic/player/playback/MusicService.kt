package com.rmusic.player.playback

import android.app.PendingIntent
import android.content.Intent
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
    }
    private var session: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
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

            override fun onMediaItemTransition(item: androidx.media3.common.MediaItem?, reason: Int) {
                if (item?.mediaId != currentId) {
                    currentId = item?.mediaId
                    attempts = 0
                    OnlineQueue.clearRecovery()
                }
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
                player.replaceMediaItem(index, item)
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
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.player?.let { if (it.mediaItemCount == 0) stopSelf() }
    }

    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
