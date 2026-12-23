package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.withLock
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Offline transfer regressions: no extension, account or real audio server is used. */
@RunWith(AndroidJUnit4::class)
class OnlineTrackCacheTest {
    private lateinit var directory: File
    private val stream = OnlineStream("https://example.invalid/audio", mapOf("X-Test" to "one-file"), 0L)

    @Before fun createIsolatedDirectory() {
        directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "online-cache-test-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After fun removeIsolatedDirectory() {
        directory.deleteRecursively()
    }

    @Test fun interruptedTransferResumesWithoutRepeatingBytesOrResolvingAgain() {
        verifyResume(prematureEnd = false)
    }

    @Test fun truncatedResponseResumesBeforePublishingTheCompletedFile() {
        verifyResume(prematureEnd = true)
    }

    private fun verifyResume(prematureEnd: Boolean) {
        val bytes = ByteArray(160 * 1024 + 19) { (it * 31 % 251).toByte() }
        val breakAt = 31_237
        val session = OnlineTrackCache.Session(File(directory, "resume.audio"))
        val opens = CopyOnWriteArrayList<DataSpec>()
        val resolutions = AtomicInteger()
        val sources = AtomicInteger()

        OnlineTrackCache.download(session, {
            resolutions.incrementAndGet()
            stream
        }) {
            val first = sources.getAndIncrement() == 0
            ByteSource(bytes, opens, if (first) breakAt else null, prematureEnd)
        }

        assertNull(session.error)
        assertTrue(session.finished)
        assertEquals(bytes.size.toLong(), session.written)
        assertEquals(listOf(0L, breakAt.toLong()), opens.map { it.position })
        assertTrue(opens.all { it.uri.toString() == stream.url && it.httpRequestHeaders == stream.headers })
        assertEquals(1, resolutions.get())
        assertArrayEquals(bytes, session.completeFile().readBytes())
        assertFalse(session.partial.exists())
    }

    @Test fun aSongWaitsForTheNetworkAndGoesOnWithTheSameFile() {
        val bytes = ByteArray(96 * 1024 + 5) { (it * 13 % 251).toByte() }
        val breakAt = 20_011
        val session = OnlineTrackCache.Session(File(directory, "outage.audio"))
        val opens = CopyOnWriteArrayList<DataSpec>()
        val resolutions = AtomicInteger()
        val sources = AtomicInteger()
        val checks = AtomicInteger()
        val original = OnlineTrackCache.offline
        // The network is lost with the first interruption and is back at the third look.
        OnlineTrackCache.offline = { sources.get() > 0 && checks.incrementAndGet() < 3 }
        try {
            OnlineTrackCache.download(session, {
                resolutions.incrementAndGet()
                stream
            }) { ByteSource(bytes, opens, if (sources.getAndIncrement() == 0) breakAt else null) }
        } finally { OnlineTrackCache.offline = original }

        assertNull(session.error)
        assertTrue(session.finished)
        assertTrue("It did not wait for the network", checks.get() >= 3)
        assertEquals(1, resolutions.get())
        assertEquals(listOf(0L, breakAt.toLong()), opens.map { it.position })
        assertArrayEquals(bytes, session.completeFile().readBytes())
    }

    @Test fun forbiddenResponseClosesBeforeRenewingAndResumesTheSavedPrefix() {
        val bytes = ByteArray(96 * 1024 + 13) { (it * 17 % 251).toByte() }
        val breakAt = 8_123
        val session = OnlineTrackCache.Session(File(directory, "renewed.audio"))
        val refreshed = stream.copy(url = "https://example.invalid/renewed", headers = mapOf("X-Test" to "renewed"))
        val opens = CopyOnWriteArrayList<DataSpec>()
        val events = CopyOnWriteArrayList<String>()
        val resolutions = AtomicInteger()
        val sources = AtomicInteger()

        OnlineTrackCache.download(session, {
            val resolution = resolutions.incrementAndGet()
            events.add("resolve-$resolution")
            if (resolution == 1) stream else refreshed
        }) {
            val sourceNumber = sources.incrementAndGet()
            object : ByteSource(bytes, opens) {
                private lateinit var openedSpec: DataSpec

                override fun open(dataSpec: DataSpec): Long {
                    openedSpec = dataSpec
                    events.add("open-$sourceNumber")
                    return super.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (sourceNumber == 1) {
                        if (position >= breakAt) throw HttpDataSource.InvalidResponseCodeException(
                            403, "Forbidden", null, emptyMap(), openedSpec, ByteArray(0))
                        return super.read(buffer, offset, minOf(length, breakAt - position))
                    }
                    return super.read(buffer, offset, length)
                }

                override fun close() { events.add("close-$sourceNumber") }
            }
        }

        assertNull(session.error)
        assertTrue(session.finished)
        assertEquals(2, resolutions.get())
        assertEquals(listOf("resolve-1", "open-1", "close-1", "resolve-2", "open-2", "close-2"), events)
        assertEquals(listOf(0L, breakAt.toLong()), opens.map { it.position })
        assertEquals(listOf(stream.url, refreshed.url), opens.map { it.uri.toString() })
        assertEquals(refreshed.headers, opens.last().httpRequestHeaders)
        assertArrayEquals(bytes, session.completeFile().readBytes())
    }

    @Test fun repeatedFailuresWithoutProgressRenewOnlyAfterRetryingTheSameStream() {
        val bytes = ByteArray(80 * 1024 + 7) { (it * 23 % 251).toByte() }
        val breakAt = 5_123
        val session = OnlineTrackCache.Session(File(directory, "stalled.audio"))
        val refreshed = stream.copy(url = "https://example.invalid/after-stall")
        val opens = CopyOnWriteArrayList<DataSpec>()
        val resolutions = AtomicInteger()
        val resolutionsAtOpen = CopyOnWriteArrayList<Int>()
        val closedAtResolution = CopyOnWriteArrayList<Int>()
        val sources = AtomicInteger()
        val closed = AtomicInteger()

        OnlineTrackCache.download(session, {
            val resolution = resolutions.incrementAndGet()
            closedAtResolution.add(closed.get())
            if (resolution == 1) stream else refreshed
        }) {
            val sourceNumber = sources.incrementAndGet()
            object : ByteSource(bytes, opens, if (sourceNumber <= 3) breakAt else null) {
                override fun open(dataSpec: DataSpec): Long {
                    resolutionsAtOpen.add(resolutions.get())
                    return super.open(dataSpec)
                }

                override fun close() { closed.incrementAndGet() }
            }
        }

        assertNull(session.error)
        assertTrue(session.finished)
        assertEquals(2, resolutions.get())
        assertEquals(listOf(0, 3), closedAtResolution)
        assertEquals(listOf(1, 1, 1, 2), resolutionsAtOpen)
        assertEquals(listOf(0L, breakAt.toLong(), breakAt.toLong(), breakAt.toLong()), opens.map { it.position })
        assertEquals(listOf(stream.url, stream.url, stream.url, refreshed.url), opens.map { it.uri.toString() })
        assertEquals(4, closed.get())
        assertArrayEquals(bytes, session.completeFile().readBytes())
    }

    @Test fun transferredBytesResetTheConsecutiveStallCount() {
        val bytes = ByteArray(72 * 1024 + 5) { (it * 29 % 251).toByte() }
        val breakAt = 4_123
        val session = OnlineTrackCache.Session(File(directory, "progress.audio"))
        val opens = CopyOnWriteArrayList<DataSpec>()
        val resolutions = AtomicInteger()
        val sources = AtomicInteger()
        val stops = listOf(0, breakAt, breakAt, null)

        OnlineTrackCache.download(session, {
            resolutions.incrementAndGet()
            stream
        }) {
            ByteSource(bytes, opens, stops[sources.getAndIncrement()])
        }

        assertNull(session.error)
        assertTrue(session.finished)
        assertEquals(1, resolutions.get())
        assertEquals(listOf(0L, 0L, breakAt.toLong(), breakAt.toLong()), opens.map { it.position })
        assertArrayEquals(bytes, session.completeFile().readBytes())
    }

    @Test fun seekPastTheSavedBytesRequestsTheBlockAtTheNewPosition() {
        // 6 MB over ten minutes: the 75 s read-ahead stops the prefix near 1 MB, far from the seek.
        val bytes = ByteArray(6 * 1024 * 1024 + 321) { (it * 13 % 251).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "seek.audio"), durationMs = 600_000L)
        val blockStream = stream.copy(chunkSize = OnlineTrackCache.BLOCK_BYTES)
        val opens = CopyOnWriteArrayList<DataSpec>()
        val transfer = Executors.newSingleThreadExecutor()
        val start = Any()
        val seek = Any()
        val seekTo = 4_000_000L
        try {
            val done = transfer.submit {
                OnlineTrackCache.download(session, { blockStream }, { RangedSource(bytes, opens) }, { error("sin bloques") })
            }
            session.awaitPlaybackBufferAndAcquireReader(start, 0L)
            // Let the prefix reach its read-ahead pause before moving forward.
            val deadline = System.currentTimeMillis() + 10_000L
            while (!session.lock.withLock { session.pausedForReadAhead } && System.currentTimeMillis() < deadline) Thread.sleep(20L)
            assertTrue(session.lock.withLock { session.pausedForReadAhead })
            session.releaseReader(start)

            val file = session.awaitPlaybackBufferAndAcquireReader(seek, seekTo)
            assertTrue("el prefijo no debe llegar hasta la posición adelantada", session.lock.withLock { session.written } < seekTo)
            assertTrue(opens.any { it.position == seekTo })
            val available = session.lock.withLock { session.availableFromLocked(seekTo) }
            assertTrue(available > 0L)
            val saved = ByteArray(minOf(available, 64 * 1024L).toInt())
            java.io.RandomAccessFile(file, "r").use { it.seek(seekTo); it.readFully(saved) }
            assertArrayEquals(bytes.copyOfRange(seekTo.toInt(), seekTo.toInt() + saved.size), saved)

            // Without a reader the rest of the song, the gap before the seek included, is saved.
            session.releaseReader(seek)
            done.get(30, TimeUnit.SECONDS)
            assertNull(session.error)
            assertTrue(session.finished)
            assertEquals(bytes.size.toLong(), session.written)
            assertArrayEquals(bytes, session.completeFile().readBytes())
        } finally {
            transfer.shutdownNow()
        }
    }

    @Test fun linkThatServesOneRequestIsRenewedWithTheSameFormat() {
        // Googlevideo behaviour seen on the phone: each link answers its first range and then 403.
        val bytes = ByteArray(3 * 1024 * 1024 + 77) { (it * 11 % 251).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "renew.audio"))
        val renewals = AtomicInteger()
        val otherFormat = AtomicInteger()
        val used = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val opens = CopyOnWriteArrayList<DataSpec>()
        fun link(n: Int): OnlineStream = OnlineStream("https://example.invalid/audio?link=$n", emptyMap(), OnlineTrackCache.BLOCK_BYTES,
            refresh = { otherFormat.incrementAndGet(); error("no debe cambiar de formato") },
            renew = { link(renewals.incrementAndGet()) })

        OnlineTrackCache.download(session, { link(0) }, {
            object : DataSource {
                val inner = RangedSource(bytes, opens)
                lateinit var spec: DataSpec
                override fun addTransferListener(listener: TransferListener) = Unit
                override fun getUri(): Uri? = null
                override fun getResponseHeaders() = inner.responseHeaders
                override fun open(dataSpec: DataSpec): Long {
                    spec = dataSpec
                    if (!used.add(dataSpec.uri.toString())) throw HttpDataSource.InvalidResponseCodeException(
                        403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0))
                    return inner.open(dataSpec)
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int) = inner.read(buffer, offset, length)
                override fun close() = Unit
            }
        }, { error("sin bloques") })

        assertNull(session.error)
        assertTrue(session.finished)
        assertEquals(0, otherFormat.get())
        assertTrue(renewals.get() >= 3)
        assertArrayEquals(bytes, session.completeFile().readBytes())
    }

    @Test fun seekDoesNotWaitForTheBlockInFlight() {
        // A slow link: one megabyte takes about three seconds, so waiting for it would be heard.
        val bytes = ByteArray(6 * 1024 * 1024) { (it * 7 % 251).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "abort.audio"), durationMs = 600_000L)
        val blockStream = stream.copy(chunkSize = OnlineTrackCache.BLOCK_BYTES)
        val opens = CopyOnWriteArrayList<DataSpec>()
        val transfer = Executors.newSingleThreadExecutor()
        val start = Any()
        val seek = Any()
        val seekTo = 4_500_000L
        try {
            transfer.submit {
                OnlineTrackCache.download(session, { blockStream }, { RangedSource(bytes, opens, delayMs = 50L) }, { error("sin bloques") })
            }
            session.awaitPlaybackBufferAndAcquireReader(start, 0L)
            // Wait until the first one-megabyte block is on its way.
            val deadline = System.currentTimeMillis() + 10_000L
            while (session.lock.withLock { session.written } <= OnlineTrackCache.FIRST_BLOCK_BYTES + 32 * 1024 &&
                System.currentTimeMillis() < deadline) Thread.sleep(10L)
            session.releaseReader(start)
            val before = System.currentTimeMillis()
            session.awaitPlaybackBufferAndAcquireReader(seek, seekTo)
            val waited = System.currentTimeMillis() - before
            assertTrue("el adelanto esperó $waited ms", waited < 1_500L)
            assertTrue(opens.any { it.position == seekTo })
            assertTrue(session.lock.withLock { session.written } < OnlineTrackCache.FIRST_BLOCK_BYTES + OnlineTrackCache.BLOCK_BYTES)
            session.releaseReader(seek)
        } finally {
            session.lock.withLock { session.cancelled = true; session.changed.signalAll() }
            transfer.shutdownNow()
        }
    }

    /** Serves `Range` requests with `Content-Range` answers, like the block transfer expects. */
    private class RangedSource(private val bytes: ByteArray, private val opens: MutableList<DataSpec>, private val delayMs: Long = 0L) : DataSource {
        private var position = 0
        private var end = 0
        private var headers: Map<String, List<String>> = emptyMap()
        override fun addTransferListener(listener: TransferListener) = Unit
        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = headers
        override fun open(dataSpec: DataSpec): Long {
            opens.add(dataSpec)
            position = dataSpec.position.toInt()
            end = minOf(bytes.size.toLong(), dataSpec.position + dataSpec.length).toInt()
            headers = mapOf("Content-Range" to listOf("bytes $position-${end - 1}/${bytes.size}"))
            return (end - position).toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= end) return C.RESULT_END_OF_INPUT
            if (delayMs > 0L) Thread.sleep(delayMs)
            val count = minOf(length, end - position, if (delayMs > 0L) 16 * 1024 else Int.MAX_VALUE)
            bytes.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }
        override fun close() = Unit
    }

    @Test fun adaptiveReserveGrowsWhenTheDownloadRateIsNearTheAudioRate() {
        // 1 MB in 100 seconds is roughly 10 KB/s of audio. A transfer clearly
        // faster than that can start with a compact reserve; a weak transfer
        // receives a larger reserve before it is allowed to run dry.
        fun measuredSession(name: String, sampleBytes: Int): OnlineTrackCache.Session {
            val session = OnlineTrackCache.Session(File(directory, name), durationMs = 100_000L)
            session.lock.withLock { session.expected = 1_000_000L }
            Thread.sleep(550L) // Cross the rate sampling interval deterministically.
            session.recordWrite(sampleBytes)
            return session
        }

        val fast = measuredSession("fast.audio", 96 * 1024).metrics()
        val slow = measuredSession("slow.audio", 2 * 1024).metrics()

        assertEquals(12_000L, fast.targetBufferMs)
        assertEquals(45_000L, slow.targetBufferMs)
        assertTrue(fast.downloadBytesPerSecond > slow.downloadBytesPerSecond)
    }

    @Test fun incompleteTemporaryAudioIsNotPublishedAsACacheFile() {
        val prefixSize = 16 * 1024
        val bytes = ByteArray(96 * 1024) { (it % 239).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "prefix.audio"))
        val waitingForRest = CountDownLatch(1)
        val allowRest = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val download = executor.submit {
            OnlineTrackCache.download(session, { stream }) {
                object : ByteSource(bytes, CopyOnWriteArrayList()) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (position >= prefixSize) {
                            waitingForRest.countDown()
                            if (!allowRest.await(5, TimeUnit.SECONDS)) throw IOException("Test gate timed out")
                        }
                        return super.read(buffer, offset, minOf(length, prefixSize))
                    }
                }
            }
        }
        try {
            assertTrue("Transfer never reached the prefix", waitingForRest.await(5, TimeUnit.SECONDS))
            session.await(prefixSize.toLong())
            session.lock.withLock {
                assertFalse(session.finished)
                assertEquals(prefixSize.toLong(), session.written)
                assertNull(session.error)
            }
            assertFalse("An unfinished file must not become a completed cache entry", session.target.exists())
            assertArrayEquals(bytes.copyOf(prefixSize), session.partial.readBytes())
            allowRest.countDown()
            download.get(5, TimeUnit.SECONDS)
            assertTrue(session.finished)
            assertArrayEquals(bytes, session.completeFile().readBytes())
        } finally {
            allowRest.countDown()
            executor.shutdownNow()
            assertTrue("Transfer thread did not stop", executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun changedContentLengthDoesNotPublishCorruptAudio() {
        val bytes = ByteArray(64 * 1024) { (it % 127).toByte() }
        val session = OnlineTrackCache.Session(File(directory, "changed.audio"))
        val opens = CopyOnWriteArrayList<DataSpec>()
        val sources = AtomicInteger()
        OnlineTrackCache.download(session, { stream }) {
            val first = sources.getAndIncrement() == 0
            object : ByteSource(bytes, opens, if (first) 4_096 else null) {
                override fun open(dataSpec: DataSpec): Long =
                    super.open(dataSpec) + if (first) 0L else 11L
            }
        }
        assertNotNull(session.error)
        assertFalse(session.finished)
        assertFalse(session.target.exists())
        assertFalse(session.partial.exists())
    }

    @Test fun metadataVariantsShareRecoveryIdentityButDifferentProvidersDoNot() {
        val search = OnlineStreamRequest("provider-a", """{"id":"song-1","name":"Title"}""")
        val album = OnlineStreamRequest("provider-a", """{"album_name":"Album","name":"Title","id":"song-1"}""")
        val otherProvider = OnlineStreamRequest("provider-b", album.trackJson)
        val otherTrack = OnlineStreamRequest("provider-a", """{"id":"song-2","name":"Title"}""")
        val recovery = hashMapOf(search to "resolved-provider")
        assertEquals(search, album)
        assertEquals(search.hashCode(), album.hashCode())
        assertEquals("resolved-provider", recovery[album])
        assertNotEquals(search, otherProvider)
        assertNotEquals(search, otherTrack)
    }

    private open class ByteSource(
        private val bytes: ByteArray,
        private val opens: MutableList<DataSpec>,
        private val stopAt: Int? = null,
        private val prematureEnd: Boolean = false
    ) : DataSource {
        protected var position = 0
        private var uri: Uri? = null

        override fun addTransferListener(listener: TransferListener) = Unit
        override fun getUri(): Uri? = uri
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun open(dataSpec: DataSpec): Long {
            opens.add(dataSpec)
            uri = dataSpec.uri
            position = dataSpec.position.toInt()
            require(position in 0..bytes.size)
            return (bytes.size - position).toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (stopAt != null && position >= stopAt) {
                if (prematureEnd) return C.RESULT_END_OF_INPUT
                throw IOException("Simulated connection interruption")
            }
            if (position == bytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, bytes.size - position, (stopAt ?: bytes.size) - position)
            bytes.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun close() = Unit
    }
}
