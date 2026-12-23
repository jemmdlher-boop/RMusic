package com.rmusic.player.playback

import androidx.media3.datasource.HttpDataSource
import com.rmusic.player.engine.NoConnectionException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Tells apart why an online song stopped: a source that ended too soon, or no connection at all. */
internal object OnlinePlaybackRecovery {
    private const val MIN_TRACK_DURATION_MS = 30_000L
    private const val END_TOLERANCE_MS = 10_000L

    /** Detects a source that ends long before the duration supplied by its provider. */
    fun endedTooEarly(expectedDurationMs: Long, currentPositionMs: Long): Boolean =
        expectedDurationMs >= MIN_TRACK_DURATION_MS &&
            currentPositionMs.coerceAtLeast(0L) + END_TOLERANCE_MS < expectedDurationMs

    /**
     * True when no server answered. The song, its link and its format are not at fault then, so they
     * must not be discarded: the same ones work again as soon as the connection is back.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun isConnectionFailure(error: Throwable): Boolean {
        val causes = generateSequence(error) { it.cause }.take(16).toList()
        if (causes.any { it is HttpDataSource.InvalidResponseCodeException }) return false
        return causes.any {
            it is NoConnectionException || it is UnknownHostException || it is SocketException ||
                it is SocketTimeoutException || it is SSLException || it is HttpDataSource.HttpDataSourceException
        }
    }
}
