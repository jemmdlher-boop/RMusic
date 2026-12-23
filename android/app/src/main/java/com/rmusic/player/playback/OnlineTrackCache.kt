package com.rmusic.player.playback

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import androidx.media3.datasource.HttpDataSource
import com.rmusic.player.engine.NetworkMonitor

/** Streams into a temporary cache file while playback reads a safe prefix. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object OnlineTrackCache {
    private const val LOG_TAG = "RMusicOnline"
    private const val MAX_TRACK_BYTES = 256L * 1024 * 1024
    private const val MAX_CACHE_BYTES = 512L * 1024 * 1024
    // Use a separate namespace so files written by the old fixed-range reader
    // can never be reused by the continuous streaming path.
    private const val CACHE_DIRECTORY = "online-audio-v6"
    private const val MAX_DOWNLOAD_RETRIES = 8
    // A song whose saved audio runs out during an outage stays waiting this long and goes on by
    // itself, without an error, when the connection returns.
    private const val MAX_OUTAGE_WAIT_MS = 10L * 60L * 1000L
    private const val STARTUP_FALLBACK_BYTES = 96L * 1024L
    private const val STARTUP_MIN_BYTES = 48L * 1024L
    private const val STARTUP_MAX_BYTES = 384L * 1024L
    // Providers commonly expose audio in one-megabyte HTTP ranges. Starting
    // from a tiny prefix means the reader reaches that boundary before the
    // next HTTP request has had time to arrive, which is heard as the single
    // pause near the first minute.
    private const val BLOCK_STARTUP_MAX_BYTES = 2L * 1024L * 1024L
    private const val FAST_START_MS = 1_500L
    private const val NORMAL_START_MS = 2_500L
    private const val CAUTIOUS_START_MS = 4_500L
    private const val SLOW_START_MS = 7_000L
    private const val FAST_TARGET_BUFFER_MS = 12_000L
    private const val NORMAL_TARGET_BUFFER_MS = 25_000L
    private const val SLOW_TARGET_BUFFER_MS = 45_000L
    private const val PREFETCH_MAX_BUFFER_MS = 20_000L
    private const val REBUFFER_FAST_MS = 3_000L
    private const val REBUFFER_NORMAL_MS = 6_000L
    private const val REBUFFER_SLOW_MS = 10_000L
    private const val RATE_SAMPLE_MS = 500L
    // Audio needed before a seek past the saved bytes sounds again: about one second.
    private const val SEEK_START_MS = 1_200L
    // A seek this far ahead of the block in flight is served by a new request at once; a shorter
    // one is reached sooner by letting the current block arrive.
    private const val SEEK_ABORT_BYTES = 192L * 1024L
    // Block transfer: a small first block (the same size as a precached head) starts playback
    // quickly, then one-megabyte blocks, the size the extension engine itself uses, follow while
    // the song plays.
    const val FIRST_BLOCK_BYTES = 256L * 1024L
    const val BLOCK_BYTES = 1L * 1024L * 1024L
    // The download pauses with this much audio saved ahead of what the player has read, and asks
    // for the next block when it drops below the lower mark: blocks arrive as the song advances.
    private const val READ_AHEAD_HIGH_MS = 75_000L
    private const val READ_AHEAD_LOW_MS = 45_000L
    private val sessions = ConcurrentHashMap<String, Session>()
    @Volatile private var foregroundSessionKey: String? = null
    private val transferQueue = LinkedBlockingDeque<Runnable>()
    // The active song, the following one and a newly chosen song may transfer at once. A song
    // that waits between blocks keeps its thread, so a third one is always free for a new tap.
    private val transferExecutor = ThreadPoolExecutor(
        3, 3, 15L, TimeUnit.SECONDS, transferQueue
    ).apply { allowCoreThreadTimeOut(true) }
    // Network sources of the transfer threads; tests replace them with offline ones.
    internal var blockSourceFactory: (OnlineStream) -> DataSource = { RangedHttpDataSource() }
    internal var continuousSourceFactory: (OnlineStream) -> DataSource = { ExtensionHttpDataSource() }
    internal var offline: () -> Boolean = { NetworkMonitor.offline }
    // Cache housekeeping (listing and sorting the cache directory) must never sit between a tap
    // and the first byte of audio, so it runs on its own low-priority thread.
    private val housekeeping = ThreadPoolExecutor(
        1, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()
    ) { task -> Thread(task, "RMusicCacheTrim").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        .apply { allowCoreThreadTimeOut(true) }
    private class InvalidAudio(message: String, cause: Throwable? = null) : IOException(message, cause)
    private class TransferCancelled : IOException("La precarga ya no es necesaria")
    /** The player moved to a position the block in flight does not reach: the next request serves it. */
    private class ReaderMoved : IOException("El reproductor cambió de posición")

    internal class Session(
        val target: File,
        private val durationMs: Long = 0L,
        var prefetchOnly: Boolean = false
    ) {
        val partial = File(target.parentFile, "${target.nameWithoutExtension}-${UUID.randomUUID()}.part")
        val lock = ReentrantLock()
        val changed = lock.newCondition()
        var written = 0L
        var expected = C.LENGTH_UNSET.toLong()
        var finished = false
        var finishedAt = 0L
        var error: IOException? = null
        var readers = 0
        var transferTask: Runnable? = null
        var transferStarted = false
        var cancelled = false
        // When the user asked for this song; reported once, when its audio is ready to play.
        @Volatile var startRequestedAt = if (prefetchOnly) 0L else SystemClock.elapsedRealtime()
        private var startReported = false
        private val readerPositions = mutableMapOf<Any, Long>()
        private var rateWindowStartedAt = SystemClock.elapsedRealtime()
        private var rateWindowBytes = 0L
        private var downloadBytesPerSecond = 0L
        private var rebufferCount = 0
        private var rebufferStartedAt = 0L
        private var totalRebufferMs = 0L
        private var firstBlockStartupBytes = 0L
        /** Link a precached head came from: the transfer continues on it. */
        @Volatile var seedStream: OnlineStream? = null
        var blockMode = false
        var pausedForReadAhead = false
        /**
         * Blocks saved after a seek, beyond the contiguous prefix [written]: start -> end (exclusive).
         * They never overlap and never touch the prefix; reaching one absorbs it into [written].
         */
        private val segments = TreeMap<Long, Long>()
        /** Total bytes saved, prefix and segments alike: the retry logic measures progress with it. */
        var savedBytes = 0L

        data class Metrics(
            val downloadBytesPerSecond: Long,
            val bufferedMs: Long,
            val targetBufferMs: Long,
            val rebufferCount: Int,
            val totalRebufferMs: Long
        )

        fun await(minimum: Long) = lock.withLock {
            while (written < minimum && !finished && error == null && !cancelled) changed.await()
            if (cancelled) throw TransferCancelled()
            if (written < minimum) error?.let { throw it }
        }

        private fun mediaBytesPerSecondLocked(): Double = when {
            expected > 0L && durationMs > 0L -> expected.toDouble() * 1_000.0 / durationMs
            else -> 24.0 * 1024.0
        }

        private fun speedRatioLocked(): Double =
            if (downloadBytesPerSecond <= 0L) 0.0 else downloadBytesPerSecond / mediaBytesPerSecondLocked()

        private fun startupBufferMsLocked(): Long = when {
            speedRatioLocked() >= 3.0 -> FAST_START_MS
            speedRatioLocked() >= 1.5 -> NORMAL_START_MS
            speedRatioLocked() >= 1.0 -> CAUTIOUS_START_MS
            downloadBytesPerSecond > 0L -> SLOW_START_MS
            else -> NORMAL_START_MS
        }

        private fun targetBufferMsLocked(): Long = when {
            speedRatioLocked() >= 2.5 -> FAST_TARGET_BUFFER_MS
            speedRatioLocked() >= 1.2 -> NORMAL_TARGET_BUFFER_MS
            else -> SLOW_TARGET_BUFFER_MS
        }

        private fun rebufferBufferMsLocked(): Long = when {
            speedRatioLocked() >= 2.5 -> REBUFFER_FAST_MS
            speedRatioLocked() >= 1.2 -> REBUFFER_NORMAL_MS
            else -> REBUFFER_SLOW_MS
        }

        private fun bytesForMsLocked(milliseconds: Long): Long =
            (mediaBytesPerSecondLocked() * milliseconds / 1_000.0).toLong()

        private fun startupBytesLocked(): Long {
            val adaptive = if (expected > 0L && durationMs > 0L) bytesForMsLocked(startupBufferMsLocked())
                .coerceIn(STARTUP_MIN_BYTES, STARTUP_MAX_BYTES)
            else STARTUP_FALLBACK_BYTES
            return maxOf(adaptive, firstBlockStartupBytes)
        }

        /** Sets the prefix needed before the reader is exposed to a ranged source. */
        fun setFirstBlockStartupBytes(bytes: Long) = lock.withLock {
            if (written == 0L && bytes > firstBlockStartupBytes) {
                firstBlockStartupBytes = bytes.coerceIn(STARTUP_FALLBACK_BYTES, BLOCK_STARTUP_MAX_BYTES)
                changed.signalAll()
            }
        }

        private fun readerPositionLocked(): Long = readerPositions.values.maxOrNull() ?: 0L

        /** End (exclusive) of the saved bytes that run without a gap from [position]; [position] itself when it is missing. */
        fun coveredEndLocked(position: Long): Long {
            if (position < written) return written
            val segment = segments.floorEntry(position) ?: return position
            return if (segment.value > position) segment.value else position
        }

        /** Bytes that can be read from [position] without waiting for the network. */
        fun availableFromLocked(position: Long): Long = (coveredEndLocked(position) - position).coerceAtLeast(0L)

        /** Start of the next saved segment after [position]; a block request must stop there. */
        fun nextSavedStartLocked(position: Long): Long? = segments.higherKey(position)

        /** True when nothing is missing from [position] to the end of a file of known size. */
        private fun coveredToEndLocked(position: Long): Boolean = expected > 0L && coveredEndLocked(position) >= expected

        private fun bufferedMsLocked(): Long {
            if (expected <= 0L || durationMs <= 0L) return 0L
            return availableFromLocked(readerPositionLocked()) * durationMs / expected
        }

        /**
         * Where the next block starts. A reader that jumped past the saved bytes is served first, at
         * the first missing byte from its position; otherwise the prefix continues.
         */
        fun nextFetchOffset(): Long = lock.withLock {
            if (readers > 0 && expected > 0L) {
                val wanted = coveredEndLocked(readerPositionLocked())
                if (wanted < expected) return@withLock wanted
            }
            written
        }

        /**
         * True when a block being saved at [position] cannot help the player any more: it jumped
         * behind it, or far enough ahead that a new request reaches its position sooner.
         */
        fun readerLeft(position: Long): Boolean = lock.withLock {
            if (readers == 0 || expected <= 0L) return@withLock false
            val wanted = coveredEndLocked(readerPositionLocked())
            // Nothing is missing after the player: this block fills a gap it left behind.
            if (wanted >= expected) return@withLock false
            wanted < position || wanted > position + SEEK_ABORT_BYTES
        }

        /** True when the reader has less than one small block saved ahead: it may be silent. */
        fun readerStarving(): Boolean = lock.withLock {
            readers > 0 && availableFromLocked(readerPositionLocked()) < FIRST_BLOCK_BYTES
        }

        private fun shouldThrottleLocked(): Boolean {
            if (finished || cancelled) return false
            // The selected track is a sequential temporary download. Do not
            // pause it after an arbitrary time reserve: keep requesting block
            // 2, 3, and the remaining ranges until the whole song is ready.
            // Only a background prefetch is allowed to yield bandwidth.
            if (!prefetchOnly) return false
            // A queued song needs only its first block until it is actually chosen.
            if (blockMode) return written >= FIRST_BLOCK_BYTES
            if (expected <= 0L || durationMs <= 0L) return readers == 0 && written >= STARTUP_MAX_BYTES
            return bufferedMsLocked() >= PREFETCH_MAX_BUFFER_MS
        }

        private fun updateSpeedLocked(bytes: Int) {
            val now = SystemClock.elapsedRealtime()
            rateWindowBytes += bytes
            val elapsed = now - rateWindowStartedAt
            if (elapsed < RATE_SAMPLE_MS) return
            val sample = rateWindowBytes * 1_000L / elapsed.coerceAtLeast(1L)
            downloadBytesPerSecond = if (downloadBytesPerSecond == 0L) sample
                else ((downloadBytesPerSecond * 65L) + (sample * 35L)) / 100L
            rateWindowBytes = 0L
            rateWindowStartedAt = now
        }

        /** Wait until a sequential cache can safely serve the requested offset. */
        fun awaitPlaybackBufferAndAcquireReader(reader: Any, position: Long): File = lock.withLock {
            // Recovery after a rejected range restarts the temporary download at
            // byte zero, then asks Media3 to continue at its previous timestamp.
            // Do not open an empty .part file in that case: wait for the cache
            // to reach that offset plus a small reserve, otherwise the recovery
            // itself becomes the misleading "no connection" playback error.
            val resuming = position > written
            // A seek past the saved bytes is announced before waiting: the transfer then asks for the
            // block at this position instead of continuing the prefix up to it.
            if (!readerPositions.containsKey(reader)) readers++
            readerPositions[reader] = position
            prefetchOnly = false
            changed.signalAll()
            // Recomputed while waiting: once the file size and the transfer speed are known the
            // reserve becomes the adaptive one, usually smaller than the first fallback.
            // A seek sounds again after about a second of audio; the read-ahead then keeps it going.
            fun reserve(): Long = if (resuming) maxOf(bytesForMsLocked(SEEK_START_MS), STARTUP_MIN_BYTES)
                else startupBytesLocked()
            fun ready(): Boolean = availableFromLocked(position) >= reserve() || coveredToEndLocked(position) ||
                position + availableFromLocked(position) >= MAX_TRACK_BYTES
            while (!ready() && !finished && error == null && !cancelled) changed.await()
            error?.let { throw it }
            if (cancelled) throw TransferCancelled()
            if (finished && written < position)
                throw IOException("El audio temporal terminó antes de la posición solicitada")
            val readable = if (target.isFile) target else partial
            if (!readable.isFile || readable.length() == 0L)
                throw IOException("El archivo temporal de audio no está disponible")
            if (!startReported) {
                startReported = true
                if (startRequestedAt == 0L) startRequestedAt = SystemClock.elapsedRealtime()
                Log.i(LOG_TAG, "Audio listo para sonar en ${SystemClock.elapsedRealtime() - startRequestedAt} ms")
            }
            readable
        }

        fun updateReaderPosition(reader: Any, position: Long) = lock.withLock {
            if (readerPositions.containsKey(reader)) {
                readerPositions[reader] = position
                changed.signalAll()
            }
        }

        fun awaitRebuffer(reader: Any, position: Long): Long = lock.withLock {
            if (rebufferStartedAt == 0L) {
                rebufferStartedAt = SystemClock.elapsedRealtime()
                rebufferCount++
            }
            // The position is announced first, so a reader that reached a gap gets its block next.
            if (readerPositions.containsKey(reader)) readerPositions[reader] = position
            changed.signalAll()
            while (availableFromLocked(position) < bytesForMsLocked(rebufferBufferMsLocked()) &&
                !coveredToEndLocked(position) && !finished && error == null && !cancelled) changed.await()
            if (rebufferStartedAt != 0L) {
                totalRebufferMs += SystemClock.elapsedRealtime() - rebufferStartedAt
                rebufferStartedAt = 0L
            }
            error?.let { throw it }
            if (cancelled) throw TransferCancelled()
            availableFromLocked(position)
        }

        fun recordWrite(bytes: Int) = recordWriteAt(written, bytes)

        /** Marks [bytes] saved at [start]; touching the prefix extends it through any saved segments. */
        fun recordWriteAt(start: Long, bytes: Int) = lock.withLock {
            if (bytes <= 0) return@withLock
            val end = start + bytes
            if (start <= written) {
                written = maxOf(written, end)
            } else {
                var from = start
                var to = end
                segments.floorEntry(start)?.takeIf { it.value >= start }?.let { from = it.key; to = maxOf(to, it.value); segments.remove(it.key) }
                while (true) {
                    val next = segments.ceilingEntry(from) ?: break
                    if (next.key > to) break
                    to = maxOf(to, next.value)
                    segments.remove(next.key)
                }
                segments[from] = to
            }
            while (true) {
                val first = segments.firstEntry() ?: break
                if (first.key > written) break
                written = maxOf(written, first.value)
                segments.remove(first.key)
            }
            savedBytes += bytes
            updateSpeedLocked(bytes)
            changed.signalAll()
        }

        fun awaitDownloadPermit(): Boolean = lock.withLock {
            while (shouldThrottleLocked() && !cancelled && error == null) changed.await()
            !cancelled && error == null
        }

        /** Waits while the phone has no network. False when it took too long or the song is not needed any more. */
        fun awaitNetwork(limitMs: Long, offline: () -> Boolean): Boolean = lock.withLock {
            val deadline = SystemClock.elapsedRealtime() + limitMs
            while (offline() && !cancelled && error == null && SystemClock.elapsedRealtime() < deadline)
                changed.await(500L, TimeUnit.MILLISECONDS)
            !offline() && !cancelled && error == null
        }

        fun awaitPrefetchRecheck() = lock.withLock {
            if (!cancelled && error == null) changed.await(250L, TimeUnit.MILLISECONDS)
        }

        fun cancelIfIdle() = lock.withLock {
            if (readers == 0 && !finished) {
                cancelled = true
                changed.signalAll()
            }
        }

        fun releaseReader(reader: Any) = lock.withLock {
            if (readerPositions.remove(reader) != null) readers = (readers - 1).coerceAtLeast(0)
            changed.signalAll()
        }

        fun metrics(): Metrics = lock.withLock {
            Metrics(downloadBytesPerSecond, bufferedMsLocked(), targetBufferMsLocked(), rebufferCount, totalRebufferMs)
        }

        fun isPrefetch(): Boolean = lock.withLock { prefetchOnly }

        fun isCancelled(): Boolean = lock.withLock { cancelled }

        /** True when this song needs nothing urgent from the network right now. */
        fun isComfortable(): Boolean = lock.withLock { finished || pausedForReadAhead || cancelled || error != null }

        /**
         * Waits between blocks while enough audio is saved ahead of the player, so the next block
         * is requested as the song advances instead of the whole file at once.
         */
        fun awaitReadAhead(highMs: Long, lowMs: Long): Boolean = lock.withLock {
            fun eligible() = !prefetchOnly && readers > 0 && expected > 0L && durationMs > 0L && written < expected
            if (eligible() && bufferedMsLocked() >= highMs) {
                pausedForReadAhead = true
                changed.signalAll()
                try {
                    while (!cancelled && error == null && eligible() && bufferedMsLocked() > lowMs)
                        changed.await(1L, TimeUnit.SECONDS)
                } finally {
                    pausedForReadAhead = false
                }
            }
            !cancelled && error == null
        }

        fun isFinished(): Boolean = lock.withLock { finished }

        fun completeFile(): File = lock.withLock {
            if (finished && readers == 0 && partial.isFile && !target.isFile) partial.renameTo(target)
            if (target.isFile) target else partial
        }
    }

    // Search, home and album metadata may serialize the same track differently.
    private fun key(request: OnlineStreamRequest): String = MessageDigest.getInstance("SHA-256")
        .digest((request.source + "\n" + request.trackIdentity).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun target(context: Context, request: OnlineStreamRequest) =
        File(File(context.cacheDir, CACHE_DIRECTORY), "${key(request)}.audio")

    internal fun keyOf(request: OnlineStreamRequest): String = key(request)

    /** True while the song the user chose is still downloading: background heads must wait. */
    fun foregroundBusy(): Boolean {
        val session = foregroundSessionKey?.let(sessions::get) ?: return false
        return !session.isComfortable()
    }

    fun cached(context: Context, request: OnlineStreamRequest): Uri? {
        val file = target(context, request)
        if (!file.isFile || file.length() == 0L) return null
        file.setLastModified(System.currentTimeMillis())
        return Uri.fromFile(file)
    }

    /** Removes a completed but truncated cache entry before an automatic retry. */
    fun discard(context: Context, request: OnlineStreamRequest) {
        val name = key(request)
        val session = sessions.remove(name)
        if (session != null) {
            session.lock.withLock {
                // An already open reader keeps its own file handle. Removing the
                // path lets the retry create a fresh cache without affecting it.
                session.partial.delete()
                session.target.delete()
            }
        }
        target(context, request).delete()
    }

    private fun acquire(context: Context, request: OnlineStreamRequest,
        resolve: () -> OnlineStream, prioritize: Boolean, renew: (() -> OnlineStream)?): Session {
        clearAbandonedSessions()
        val name = key(request)
        if (prioritize) {
            foregroundSessionKey = name
            cancelIdleSessionsExcept(name)
        }
        var promoted = false
        val session = sessions.compute(name) { _, existing ->
            existing?.let { candidate ->
                candidate.lock.withLock {
                    if (candidate.cancelled || candidate.error != null ||
                        candidate.finished && !candidate.target.isFile && !candidate.partial.isFile) null
                    else {
                        if (prioritize && candidate.prefetchOnly) {
                            candidate.startRequestedAt = SystemClock.elapsedRealtime()
                            candidate.prefetchOnly = false
                            promoted = true
                            // A queued song waiting after its first block continues right away.
                            candidate.changed.signalAll()
                        }
                        candidate
                    }
                }
            } ?: Session(target(context, request), request.durationMs, prefetchOnly = !prioritize)
        }!!
        if (promoted) {
            PlaybackDiagnostics.clear(name)
            PlaybackDiagnostics.note(name, "precargada como siguiente")
        }
        session.lock.withLock {
            val existingTask = session.transferTask
            if (existingTask == null) {
                // A precached head lets playback begin before any network request is made.
                if (session.written == 0L && session.seedStream == null) {
                    PlaybackDiagnostics.clear(name)
                    OnlineHeadCache.take(context, name)?.let { head ->
                        if (seedFromHead(session, head, renew)) PlaybackDiagnostics.note(name, "inicio precargado")
                    }
                }
                // Fill a temporary cache file block by block. Playback opens it
                // after the short startup reserve is ready.
                val task = Runnable {
                    session.lock.withLock { session.transferStarted = true }
                    download(session, resolve, blockSourceFactory, continuousSourceFactory)
                }
                session.transferTask = task
                if (prioritize) {
                    transferQueue.offerFirst(task)
                    transferExecutor.prestartCoreThread()
                } else {
                    transferExecutor.execute(task)
                }
            } else if (prioritize && !session.transferStarted && transferQueue.remove(existingTask)) {
                // A song selected by the user always takes precedence over a
                // queued background prefetch.
                transferQueue.offerFirst(existingTask)
                transferExecutor.prestartCoreThread()
            }
        }
        return session
    }

    /** A newly selected song cancels queued or idle data that cannot help it. */
    private fun cancelIdleSessionsExcept(activeKey: String) {
        sessions.forEach { (key, candidate) ->
            if (key == activeKey) return@forEach
            candidate.cancelIfIdle()
            candidate.transferTask?.let { transferQueue.remove(it) }
        }
    }

    /** A prefetch waits until the selected song has been cached in full. */
    private fun awaitDownloadPermit(session: Session): Boolean {
        while (session.awaitDownloadPermit()) {
            if (!session.isPrefetch()) return true
            val foreground = foregroundSessionKey?.let(sessions::get)
            if (foreground == null || foreground === session) return true
            // A following song must never compete with the current one's
            // sequence of range requests. This preserves the priority of the
            // first, second, third and all remaining blocks of the selected
            // track, which prevents the familiar pause at the first boundary.
            if (foreground.isComfortable()) return true
            session.awaitPrefetchRecheck()
        }
        return false
    }

    /** Discard completed sessions that Media3 never opened after a short grace period. */
    private fun clearAbandonedSessions() {
        val now = SystemClock.elapsedRealtime()
        sessions.forEach { (name, candidate) ->
            val expired = candidate.lock.withLock {
                candidate.finished && candidate.readers == 0 && candidate.target.isFile &&
                    now - candidate.finishedAt > 60_000L
            }
            if (expired) sessions.remove(name, candidate)
        }
    }

    fun start(context: Context, request: OnlineStreamRequest, resolve: () -> OnlineStream,
        prioritize: Boolean = true, renew: (() -> OnlineStream)? = null): Uri {
        cached(context, request)?.let {
            if (prioritize) key(request).let { name ->
                PlaybackDiagnostics.clear(name)
                PlaybackDiagnostics.note(name, "guardada en el teléfono")
            }
            return it
        }
        acquire(context, request, resolve, prioritize, renew)
        val name = key(request)
        return Uri.Builder().scheme("rmusic-cache").authority("track").appendPath(name).build()
    }

    fun session(uri: Uri): Session = sessions[uri.lastPathSegment]
        ?: throw IOException("La preparacion de audio ya no esta disponible")

    fun metrics(uri: Uri): Session.Metrics? = sessions[uri.lastPathSegment]?.metrics()

    fun releaseReader(session: Session, reader: Any) {
        session.releaseReader(reader)
        if (foregroundSessionKey != session.target.nameWithoutExtension) session.cancelIfIdle()
        val completed = session.completeFile()
        if (completed == session.target && completed.isFile) {
            sessions.remove(session.target.nameWithoutExtension, session)
        }
        if (session.lock.withLock { session.error != null && session.readers == 0 }) session.partial.delete()
    }

    /**
     * Moves a precached head into a new session's file: playback can start from it at once and
     * the transfer continues from its end, on the same link.
     */
    internal fun seedFromHead(session: Session, head: OnlineHeadCache.Head, renew: (() -> OnlineStream)?): Boolean =
        session.lock.withLock {
            if (session.written != 0L || session.transferTask != null || head.length <= 0L || head.total < head.length) {
                head.file.delete()
                return@withLock false
            }
            session.target.parentFile?.mkdirs()
            val moved = head.file.renameTo(session.partial) ||
                runCatching { head.file.copyTo(session.partial, overwrite = true); true }.getOrDefault(false)
            head.file.delete()
            if (!moved || session.partial.length() != head.length) {
                session.partial.delete()
                return@withLock false
            }
            session.written = head.length
            session.expected = head.total
            session.seedStream = OnlineStream(head.url, head.headers, BLOCK_BYTES, reused = true, refresh = renew, renew = renew)
            session.changed.signalAll()
            Log.i(LOG_TAG, "Arranque desde el inicio precargado (${head.length / 1024} KB)")
            true
        }

    internal fun download(session: Session, resolve: () -> OnlineStream,
        createBlockSource: (OnlineStream) -> DataSource = { RangedHttpDataSource() },
        createSource: (OnlineStream) -> DataSource = { ExtensionHttpDataSource() }) {
        val directory = session.target.parentFile!!.apply { mkdirs() }
        // Making room is not needed to start streaming: it runs beside the resolve and the connect.
        trimLater(directory, MAX_CACHE_BYTES - MAX_TRACK_BYTES)
        var source: DataSource? = null
        try {
            // A song started from a precached head continues on the exact link the head came from.
            var stream = session.seedStream ?: resolve()
            // Links that come with a block size are read in byte ranges, like the extension engine
            // does; a server that ignores ranges falls back to one continuous response.
            var blocks = stream.chunkSize > 0L
            val seeded = session.lock.withLock { session.blockMode = blocks; session.written > 0L }
            RandomAccessFile(session.partial, "rw").use { output ->
                if (!seeded) output.setLength(0L)
                val buffer = ByteArray(64 * 1024)
                var retries = 0
                var failuresWithoutProgress = 0
                // Fresh links of the same format asked in a row without a byte saved in between.
                var renewalsWithoutProgress = 0
                while (true) {
                    var offset = session.written
                    var savedAtStart = session.lock.withLock { session.savedBytes }
                    if (blocks && session.lock.withLock { session.expected > 0L && session.written >= session.expected }) break
                    try {
                        if (!awaitDownloadPermit(session)) throw TransferCancelled()
                        if (blocks) {
                            if (!session.awaitReadAhead(READ_AHEAD_HIGH_MS, READ_AHEAD_LOW_MS)) throw TransferCancelled()
                            // After a seek this is the block at the new position, not the next one of the prefix.
                            offset = session.nextFetchOffset()
                            savedAtStart = session.lock.withLock { session.savedBytes }
                            val known = session.lock.withLock { session.expected }
                            val seekBlock = offset > session.lock.withLock { session.written }
                            var length = when {
                                offset < FIRST_BLOCK_BYTES -> FIRST_BLOCK_BYTES - offset
                                // A small block first, so a song that was moved forward sounds again quickly.
                                seekBlock && session.readerStarving() -> FIRST_BLOCK_BYTES
                                else -> maxOf(stream.chunkSize, FIRST_BLOCK_BYTES)
                            }
                            if (known > 0L) length = minOf(length, known - offset)
                            session.lock.withLock { session.nextSavedStartLocked(offset) }?.let { length = minOf(length, it - offset) }
                            if (seekBlock) Log.i(LOG_TAG, "Bloque pedido en la posición adelantada: $offset (${length / 1024} KB)")
                            val upstream = createBlockSource(stream)
                            source = upstream
                            val opened = upstream.open(DataSpec.Builder().setUri(Uri.parse(stream.url))
                                .setPosition(offset).setLength(length).setHttpRequestHeaders(stream.headers).build())
                            val range = ContentRange.parse(upstream.responseHeaders)
                            if (range == null) {
                                // The server ignored the byte range and is sending the whole file. Keep
                                // this very response as one continuous transfer, skipping the saved prefix.
                                Log.i(LOG_TAG, "El servidor no admite bloques; se continúa con una sola respuesta")
                                blocks = false
                                session.lock.withLock { session.blockMode = false }
                                acceptTotal(session, opened)
                                offset = session.written
                                skip(upstream, offset, buffer)
                                output.seek(offset)
                                copyContinuous(session, upstream, output, buffer)
                                if (session.expected != C.LENGTH_UNSET.toLong() && session.written != session.expected)
                                    throw EOFException("El audio llego incompleto")
                                break
                            }
                            if (range.start != offset) {
                                Log.w(LOG_TAG, "El proveedor respondió otro bloque (${range.start} en vez de $offset); descarga continua")
                                blocks = false
                                session.lock.withLock { session.blockMode = false }
                                continue
                            }
                            acceptTotal(session, range.total)
                            val reached = copyBlock(session, upstream, output, buffer, offset, range.end + 1)
                            if (reached < range.end + 1) throw EOFException("El bloque de audio llegó incompleto")
                            // Without a total, a block shorter than requested is the end of the file.
                            if (range.total < 0L && range.length < length) session.lock.withLock {
                                session.expected = session.written
                                session.changed.signalAll()
                            }
                            retries = 0
                            failuresWithoutProgress = 0
                            renewalsWithoutProgress = 0
                            continue
                        }
                        offset = session.written
                        output.seek(offset)
                        val upstream = createSource(stream)
                        source = upstream
                        val remaining = upstream.open(DataSpec.Builder().setUri(Uri.parse(stream.url))
                            .setPosition(offset).setHttpRequestHeaders(stream.headers).build())
                        val total = if (remaining == C.LENGTH_UNSET.toLong()) remaining else offset + remaining
                        if (total > MAX_TRACK_BYTES) throw InvalidAudio("El audio supera el espacio temporal permitido")
                        session.lock.withLock {
                            if (session.expected != C.LENGTH_UNSET.toLong() && total != C.LENGTH_UNSET.toLong() && total != session.expected)
                                throw InvalidAudio("El tamaño del audio cambió durante la carga")
                            if (total != C.LENGTH_UNSET.toLong()) session.expected = total
                            session.changed.signalAll()
                        }
                        copyContinuous(session, upstream, output, buffer)
                        if (session.expected != C.LENGTH_UNSET.toLong() && session.written != session.expected)
                            throw EOFException("El audio llego incompleto")
                        break
                    } catch (error: IOException) {
                        if (error is TransferCancelled) throw error
                        if (error is ReaderMoved) {
                            Log.i(LOG_TAG, "Bloque interrumpido: el reproductor se movió a otra posición")
                            continue
                        }
                        val http = generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                            .firstOrNull()
                        // Without a known size, a block that starts exactly at the end of the file is
                        // refused with 416: that is the end of the song, not a failure.
                        if (blocks && http?.responseCode == 416 && session.written > 0L &&
                            session.lock.withLock { session.expected == C.LENGTH_UNSET.toLong() }) {
                            session.lock.withLock {
                                session.expected = session.written
                                session.changed.signalAll()
                            }
                            continue
                        }
                        // Without a network nothing was refused: the retries are kept for when there is one.
                        if (http == null && error !is InvalidAudio && offline()) {
                            Log.i(LOG_TAG, "Sin red en ${session.written} bytes; se espera a que vuelva")
                            if (session.awaitNetwork(MAX_OUTAGE_WAIT_MS, offline)) {
                                retries = 0
                                failuresWithoutProgress = 0
                                renewalsWithoutProgress = 0
                                continue
                            }
                            if (session.isCancelled()) throw TransferCancelled()
                            throw error
                        }
                        // A link taken from the resolver cache (or a precached head) may have expired or
                        // belong to another network. Its first failure without progress is treated as
                        // exactly that, whatever the error, and the link is renewed at once.
                        val progressed = session.lock.withLock { session.savedBytes } != savedAtStart
                        val staleLink = stream.reused && !progressed
                        val retryable = staleLink || http == null || http.responseCode == 401 || http.responseCode == 403 ||
                            http.responseCode == 408 || http.responseCode == 429 || http.responseCode in 500..599
                        if (error is InvalidAudio || !retryable || retries++ >= MAX_DOWNLOAD_RETRIES || Thread.currentThread().isInterrupted) throw error
                        Log.w(LOG_TAG, "Reintentando audio en ${session.written} bytes; intento $retries/$MAX_DOWNLOAD_RETRIES", error)
                        val failedSource = source
                        source = null
                        runCatching { failedSource?.close() }
                        failuresWithoutProgress = if (!progressed) failuresWithoutProgress + 1 else 0
                        if (progressed) renewalsWithoutProgress = 0
                        // A 401/403 means this link cannot serve the remaining bytes. Ask its
                        // extension for the next candidate, rather than asking the exact same
                        // signed URL again.
                        var renewed = false
                        if (http?.responseCode == 401 || http?.responseCode == 403 || failuresWithoutProgress >= 2 || staleLink) {
                            // Same format first: the saved bytes stay valid and the song keeps playing.
                            // Only a refusal says anything about the format: with a connection that comes and
                            // goes, another format would fail the same and the good one would stay discarded.
                            val sameFile = stream.renew != null && (renewalsWithoutProgress < 2 || http == null && !NetworkMonitor.connected)
                            val replacement: OnlineStream? = runCatching<OnlineStream> {
                                if (sameFile) stream.renew!!.invoke() else stream.refresh?.invoke() ?: resolve()
                            }.getOrNull()
                            if (replacement != null) {
                                renewalsWithoutProgress = if (sameFile) renewalsWithoutProgress + 1 else 0
                                Log.i(LOG_TAG, if (sameFile) "Enlace renovado del mismo formato en ${session.written} bytes"
                                    else "Cambiando a otro formato de audio")
                                // The size check of every later block guarantees the new link serves
                                // the same file the saved bytes came from.
                                stream = replacement
                                failuresWithoutProgress = 0
                                renewed = true
                            }
                        }
                        // A new link is tried at once: a seek waiting for this block must not wait more.
                        if (!renewed) Thread.sleep(150L * retries)
                    } finally {
                        source?.close()
                        source = null
                    }
                }
            }
            session.lock.withLock {
                if (session.written == 0L)
                    throw IOException("El audio llego incompleto")
                session.finished = true
                session.finishedAt = SystemClock.elapsedRealtime()
                session.changed.signalAll()
            }
            // The reader may open immediately after the completion signal.
            session.completeFile()
            trimLater(directory, MAX_CACHE_BYTES)
        } catch (error: Exception) {
            if (error is TransferCancelled) {
                sessions.remove(session.target.nameWithoutExtension, session)
                if (session.lock.withLock { session.readers == 0 }) session.partial.delete()
                return
            }
            session.lock.withLock {
                session.error = if (error is IOException) error else IOException("No se pudo preparar el audio", error)
                session.changed.signalAll()
            }
            Log.e(LOG_TAG, "Falló la caché en ${session.written} bytes; esperados=${session.expected}", error)
            sessions.remove(session.target.nameWithoutExtension, session)
            if (session.lock.withLock { session.readers == 0 }) session.partial.delete()
        } finally {
            source?.close()
        }
    }

    /** Accepts the file size a response reports; a different size means a different file. */
    private fun acceptTotal(session: Session, total: Long) = session.lock.withLock {
        if (total < 0L) return@withLock
        if (total > MAX_TRACK_BYTES) throw InvalidAudio("El audio supera el espacio temporal permitido")
        if (session.expected != C.LENGTH_UNSET.toLong() && total != session.expected)
            throw InvalidAudio("El tamaño del audio cambió durante la carga")
        session.expected = total
        session.changed.signalAll()
    }

    /**
     * Reads one block into the file at [start]: never pauses in the middle of it, so no connection
     * is left waiting. Returns the position reached.
     */
    private fun copyBlock(session: Session, upstream: DataSource, output: RandomAccessFile, buffer: ByteArray,
        start: Long, endExclusive: Long): Long {
        var position = start
        output.seek(start)
        while (position < endExclusive) {
            if (session.isCancelled()) throw TransferCancelled()
            // A seek must not wait for the rest of a one-megabyte block it does not need.
            if (session.readerLeft(position)) throw ReaderMoved()
            val count = upstream.read(buffer, 0, minOf(buffer.size.toLong(), endExclusive - position).toInt())
            if (count == C.RESULT_END_OF_INPUT) break
            if (count <= 0) continue
            save(session, output, buffer, position, count)
            position += count
        }
        return position
    }

    private fun copyContinuous(session: Session, upstream: DataSource, output: RandomAccessFile, buffer: ByteArray) {
        while (true) {
            if (!awaitDownloadPermit(session)) throw TransferCancelled()
            val count = upstream.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            if (count <= 0) continue
            save(session, output, buffer, session.written, count)
        }
    }

    private fun save(session: Session, output: RandomAccessFile, buffer: ByteArray, position: Long, count: Int) {
        if (position + count > MAX_TRACK_BYTES) throw InvalidAudio("El audio supera el espacio temporal permitido")
        try { output.write(buffer, 0, count) }
        catch (error: IOException) { throw InvalidAudio("No se pudo guardar el audio temporal", error) }
        session.recordWriteAt(position, count)
    }

    private fun skip(upstream: DataSource, bytes: Long, buffer: ByteArray) {
        var left = bytes
        while (left > 0L) {
            val count = upstream.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (count == C.RESULT_END_OF_INPUT) throw EOFException("La respuesta de audio terminó antes de la posición solicitada")
            if (count > 0) left -= count
        }
    }

    private fun trimLater(directory: File, limit: Long) {
        // An exception in this thread would end the process, and a failed trim is harmless.
        runCatching { housekeeping.execute { runCatching { trim(directory, limit) } } }
    }

    private fun trim(directory: File, limit: Long) {
        val protectedFiles = sessions.values.filter { it.lock.withLock { it.readers > 0 || !it.finished && it.error == null } }.map { it.target }.toSet()
        val files = directory.listFiles()?.filter { it.isFile && it.extension == "audio" }
            ?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        for (file in files) {
            if (size <= limit) break
            if (file in protectedFiles) continue
            val length = file.length()
            if (file.delete()) size -= length
        }
    }
}
