package com.rmusic.player.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnlinePlaybackRecoveryTest {
    @Test fun retriesAFullLengthTrackThatStopsAtTheFirstBlock() {
        // The captured failure ends at 0:53 while provider metadata says 2:39.
        assertTrue(OnlinePlaybackRecovery.endedTooEarly(159_000L, 53_000L))
    }

    @Test fun doesNotRetryANearCompleteOrShortTrack() {
        assertFalse(OnlinePlaybackRecovery.endedTooEarly(159_000L, 151_000L))
        assertFalse(OnlinePlaybackRecovery.endedTooEarly(20_000L, 2_000L))
    }
}
