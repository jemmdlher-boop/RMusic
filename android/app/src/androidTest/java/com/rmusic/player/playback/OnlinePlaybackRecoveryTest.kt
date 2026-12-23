package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.net.UnknownHostException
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

    @Test fun aLostConnectionIsNotTheFaultOfTheSong() {
        val offline = IOException("YouTube no entregó audio para esta canción", UnknownHostException("music.youtube.com"))
        assertTrue(OnlinePlaybackRecovery.isConnectionFailure(offline))
    }

    @Test fun aRefusedLinkOrABrokenFileIsNotALostConnection() {
        val spec = DataSpec(Uri.parse("https://example.invalid/audio"))
        val refused = HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), spec, ByteArray(0))
        assertFalse(OnlinePlaybackRecovery.isConnectionFailure(IOException(refused)))
        assertFalse(OnlinePlaybackRecovery.isConnectionFailure(IOException("Audio dañado")))
    }
}
