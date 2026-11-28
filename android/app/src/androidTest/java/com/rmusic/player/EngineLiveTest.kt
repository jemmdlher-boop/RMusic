package com.rmusic.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import com.rmusic.player.engine.MusicEngine
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Network checks of the built-in engine; run with -e live true. FFmpeg is always checked. */
@RunWith(AndroidJUnit4::class)
class EngineLiveTest {
    @Test fun engineWorksOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = File(context.cacheDir, "engine-test.wav")
        val session = FFmpegKit.executeWithArguments(arrayOf("-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=0.1", audio.absolutePath))
        assertTrue("FFmpeg cannot run on device", ReturnCode.isSuccess(session.returnCode))
        audio.delete()
        if (InstrumentationRegistry.getArguments().getString("live") != "true") return
        val home = MusicEngine.homeFeed(context).optJSONArray("sections")
        assertTrue(home != null && home.length() > 0)
        val tracks = MusicEngine.search(context, "Daft Punk Get Lucky", "tracks", 5)
        assertTrue(tracks.isNotEmpty())
        val albums = MusicEngine.search(context, "Junior H", "albums", 5)
        assertTrue(DownloadSearch.detailItems(MusicEngine.details(context, "album", albums.first().getString("id"))).any { DownloadSearch.kind(it) == "track" })
        val stream = MusicEngine.resolveStream(context, tracks.first())
        assertTrue(stream.url.startsWith("https://"))
        val directory = File(context.cacheDir, "download-smoke").apply { mkdirs() }
        try {
            val result = MusicEngine.download(context, tracks.first(), "opus", directory, { false }) { _, _ -> }
            val media = FFprobeKit.getMediaInformation(result.file.absolutePath).mediaInformation
            assertTrue(media != null && media.streams.any { it.type == "audio" })
        } finally { directory.deleteRecursively() }
    }
}
