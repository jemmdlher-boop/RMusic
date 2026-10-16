package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProgressiveAudioDataSourceTest {
    private lateinit var directory: File
    private val uri = Uri.parse("rmusic-cache://track/test")

    @Before fun setUp() {
        directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "progressive-test-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After fun tearDown() { directory.deleteRecursively() }

    @Test fun unknownLengthKeepsReadingAfterTheInitialPrefix() {
        val prefix = 128 * 1024
        val bytes = ByteArray(512 * 1024 + 17) { (it % 251).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "growing.audio"))
        session.partial.writeBytes(bytes.copyOf(prefix))
        session.written = prefix.toLong()
        val source = ProgressiveAudioDataSource { session }
        val executor = Executors.newSingleThreadExecutor()
        val prefixConsumed = CountDownLatch(1)
        try {
            assertEquals("The downloaded prefix must not be advertised as the entire song",
                C.LENGTH_UNSET.toLong(), source.open(DataSpec.Builder().setUri(uri).build()))
            val read = executor.submit<ByteArray> {
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = source.read(buffer, 0, buffer.size)
                    if (count == C.RESULT_END_OF_INPUT) break
                    result.write(buffer, 0, count)
                    if (result.size() == prefix) prefixConsumed.countDown()
                }
                result.toByteArray()
            }
            assertTrue(prefixConsumed.await(5, TimeUnit.SECONDS))
            assertFalse("A temporary lack of bytes is not EOF", read.isDone)
            session.partial.appendBytes(bytes.copyOfRange(prefix, bytes.size))
            session.lock.withLock {
                session.written = bytes.size.toLong()
                session.finished = true
                session.changed.signalAll()
            }
            assertArrayEquals(bytes, read.get(5, TimeUnit.SECONDS))
        } finally {
            session.lock.withLock { session.finished = true; session.changed.signalAll() }
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            source.close()
        }
        assertEquals(0, session.readers)
    }

    @Test fun seekingPastAnUnknownLengthPrefixDoesNotAdvertiseZeroLength() {
        val session = OnlineTrackCache.Session(File(directory, "seek.audio"))
        session.partial.writeBytes(ByteArray(128 * 1024))
        session.written = session.partial.length()
        val source = ProgressiveAudioDataSource { session }
        try {
            assertEquals(C.LENGTH_UNSET.toLong(), source.open(DataSpec.Builder()
                .setUri(uri).setPosition(256L * 1024L).build()))
        } finally { source.close() }
        assertEquals(0, session.readers)
    }

    @Test fun completedUnknownLengthFileReportsRemainingLengthAndHonorsReadLimit() {
        val bytes = ByteArray(32 * 1024) { (it % 241).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "finished.audio"))
        session.partial.writeBytes(bytes)
        session.written = bytes.size.toLong()
        session.finished = true
        val source = ProgressiveAudioDataSource { session }
        try {
            assertEquals(bytes.size - 10L, source.open(DataSpec.Builder().setUri(uri).setPosition(10L).build()))
            source.close()
            assertEquals(7L, source.open(DataSpec.Builder().setUri(uri).setPosition(10L).setLength(7L).build()))
            val read = ByteArray(20)
            assertEquals(7, source.read(read, 0, read.size))
            assertArrayEquals(bytes.copyOfRange(10, 17), read.copyOf(7))
            assertEquals(C.RESULT_END_OF_INPUT, source.read(read, 0, read.size))
        } finally { source.close() }
        assertEquals(0, session.readers)
    }
}
