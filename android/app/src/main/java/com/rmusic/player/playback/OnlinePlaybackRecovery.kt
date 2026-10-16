package com.rmusic.player.playback

/** Detects a source that ends long before the duration supplied by its provider. */
internal object OnlinePlaybackRecovery {
    private const val MIN_TRACK_DURATION_MS = 30_000L
    private const val END_TOLERANCE_MS = 10_000L

    fun endedTooEarly(expectedDurationMs: Long, currentPositionMs: Long): Boolean =
        expectedDurationMs >= MIN_TRACK_DURATION_MS &&
            currentPositionMs.coerceAtLeast(0L) + END_TOLERANCE_MS < expectedDurationMs
}
