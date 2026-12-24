package com.rmusic.player.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.rmusic.player.data.Song
import com.rmusic.player.engine.NetworkMonitor
import org.json.JSONObject

class PlayerController(context: Context, private val onChange: () -> Unit) : Player.Listener {
    private companion object {
        const val NO_CONNECTION = "No hay conexión a internet. La canción seguirá cuando vuelva."
    }
    private val appContext = context.applicationContext
    private val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, MusicService::class.java))).buildAsync()
    private var controller: MediaController? = null
    private var pending: Pair<Song, List<Song>>? = null
    private var activeQueue: List<Song> = emptyList()
    /** The songs of the current queue, in order. */
    val queue: List<Song> get() { restoreQueueFromSession(); return activeQueue }
    val currentSong: Song? get() {
        restoreQueueFromSession()
        return activeQueue.firstOrNull { it.id == currentMediaId }
    }

    private fun restoreQueueFromSession() {
        val player = controller ?: return
        if (activeQueue.isNotEmpty() || player.mediaItemCount == 0) return
        activeQueue = (0 until player.mediaItemCount).mapNotNull { index ->
            val item = player.getMediaItemAt(index)
            val id = item.mediaId.toLongOrNull() ?: return@mapNotNull null
            val extras = item.mediaMetadata.extras
            // The saved URI first: a retried item carries an extra parameter in its own URI.
            val uri = extras?.getString("rmusic_uri")?.let(Uri::parse)
                ?: item.localConfiguration?.uri
                ?: return@mapNotNull null
            val track = if (uri.scheme == "rmusic-online")
                runCatching { JSONObject(uri.getQueryParameter("track").orEmpty()) }.getOrNull() else null
            Song(id = id,
                title = item.mediaMetadata.title?.toString().orEmpty().ifBlank { track?.optString("name").orEmpty() },
                artist = item.mediaMetadata.artist?.toString().orEmpty().ifBlank { track?.optString("artists").orEmpty() },
                album = item.mediaMetadata.albumTitle?.toString().orEmpty().ifBlank { track?.optString("album_name").orEmpty() },
                duration = extras?.getLong("rmusic_duration") ?: track?.optLong("duration_ms") ?: 0L,
                dateAdded = 0L,
                uri = uri,
                artworkUri = item.mediaMetadata.artworkUri
                    ?: extras?.getString("rmusic_artwork")?.let(Uri::parse)
                    ?: Uri.parse(track?.optString("cover_url").orEmpty()))
        }
    }
    private var describedError: androidx.media3.common.PlaybackException? = null
    private var errorText: String? = null
    /** What to tell the user about the song that stopped, or null while nothing is wrong. */
    val playbackError: String? get() {
        val player = controller ?: return null
        val error = player.playerError
        if (error == null) {
            describedError = null
            // The saved audio ran out during an outage: the song waits instead of failing (OnlineTrackCache).
            val waiting = NetworkMonitor.offline && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING &&
                player.currentMediaItem?.mediaMetadata?.extras?.getString("rmusic_uri")?.startsWith("rmusic-online") == true
            return if (waiting) NO_CONNECTION else null
        }
        // Described once: the text must keep the reason of the failure, not follow the connection afterwards.
        if (describedError?.errorInfoEquals(error) != true) {
            describedError = error
            errorText = describe(error)
        }
        return errorText
    }

    private fun describe(error: androidx.media3.common.PlaybackException): String {
        if (NetworkMonitor.offline) return NO_CONNECTION
        if (!NetworkMonitor.connected) return "La red todavía no responde. La canción seguirá en cuanto lo haga."
        val httpError = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        return when (httpError?.responseCode) {
            401, 403 -> "YouTube rechazó el enlace de audio. Vuelve a intentarlo en unos segundos."
            404, 410 -> "El enlace de audio ya no está disponible. Vuelve a abrir la canción para obtener otro."
            else -> "No se pudo reproducir el audio. Vuelve a abrir la canción o prueba con otra."
        }
    }

    init {
        future.addListener({
            controller = runCatching { future.get() }.getOrNull()?.also { it.addListener(this) }
            restoreQueueFromSession()
            pending?.let { (song, queue) -> play(song, queue) }
            pending = null
            onChange()
        }, MoreExecutors.directExecutor())
    }

    val isPlaying: Boolean get() = controller?.isPlaying == true
    val position: Long get() = controller?.currentPosition ?: 0L
    val duration: Long get() = controller?.duration?.coerceAtLeast(0L) ?: 0L
    val currentMediaId: Long? get() = controller?.currentMediaItem?.mediaId?.toLongOrNull()
    val shuffleEnabled: Boolean get() = controller?.shuffleModeEnabled == true
    val repeatMode: Int get() = controller?.repeatMode ?: Player.REPEAT_MODE_OFF

    fun play(song: Song, queue: List<Song>) {
        val index = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        // Start resolving immediately even while the media session is connecting.
        OnlineQueue.startPlayback(appContext, song.uri)
        OnlineQueue.prefetchNext(appContext, queue, index)
        val player = controller ?: run { pending = song to queue; return }
        val sameQueue = activeQueue.size == queue.size &&
            activeQueue.indices.all { activeQueue[it].id == queue[it].id } &&
            player.mediaItemCount == queue.size
        activeQueue = queue
        if (sameQueue) {
            // Changing a track inside the same album or playlist must not send
            // the complete queue through the media-session binder again.
            player.seekTo(index, 0L)
            player.play()
            return
        }
        player.setMediaItems(queue.map(::mediaItem), index, 0L)
        player.prepare()
        player.play()
    }

    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else it.play() } }
    fun pause() { controller?.pause() }
    fun next() { controller?.seekToNextMediaItem() }
    fun previous() { controller?.seekToPreviousMediaItem() }
    fun seek(position: Long) { controller?.seekTo(position) }
    fun toggleShuffle() {
        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        onChange()
    }
    fun cycleRepeatMode() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
        onChange()
    }
    fun release() { controller?.removeListener(this); MediaController.releaseFuture(future) }
    override fun onEvents(player: Player, events: Player.Events) = onChange()

    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
        onChange()
    }

    private fun mediaItem(song: Song) = MediaItem.Builder()
        .setMediaId(song.id.toString())
        .setUri(song.uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artist)
                .setAlbumTitle(song.album)
                .setArtworkUri(song.artworkUri)
                .setExtras(Bundle().apply {
                    putString("rmusic_uri", song.uri.toString())
                    putString("rmusic_artwork", song.artworkUri.toString())
                    putLong("rmusic_duration", song.duration)
                })
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsPlayable(true)
                .build()
        )
        .build()
}
