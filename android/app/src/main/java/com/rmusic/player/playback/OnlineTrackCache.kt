package com.rmusic.player.playback

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import androidx.media3.datasource.HttpDataSource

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
    private val sessions = ConcurrentHashMap<String, Session>()
    @Volatile private var foregroundSessionKey: String? = null
    private val transferQueue = LinkedBlockingDeque<Runnable>()
    // The active song and one following song may transfer concurrently. This
    // keeps the queue ready without allowing many selections to exhaust the
    // phone's connections, memory, or battery.
    private val transferExecutor = ThreadPoolExecutor(
        2, 2, 15L, TimeUnit.SECONDS, transferQueue
    ).apply { allowCoreThreadTimeOut(true) }
    private class InvalidAudio(message: String, cause: Throwable? = null) : IOException(message, cause)
    private class TransferCancelled : IOException("La precarga ya no es necesaria")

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
        private val readerPositions = mutableMapOf<Any, Long>()
        private var rateWindowStartedAt = SystemClock.elapsedRealtime()
        private var rateWindowBytes = 0L
        private var downloadBytesPerSecond = 0L
        private var rebufferCount = 0
        private var rebufferStartedAt = 0L
        private var totalRebufferMs = 0L
        private var firstBlockStartupBytes = 0L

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

        private fun bufferedMsLocked(): Long {
            if (expected <= 0L || durationMs <= 0L) return 0L
            return ((written - readerPositionLocked()).coerceAtLeast(0L) * durationMs / expected)
        }

        private fun shouldThrottleLocked(): Boolean {
            if (finished || cancelled) return false
            // The selected track is a sequential temporary download. Do not
            // pause it after an arbitrary time reserve: keep requesting block
            // 2, 3, and the remaining ranges until the whole song is ready.
            // Only a background prefetch is allowed to yield bandwidth.
            if (!prefetchOnly) return false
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
            val reserve = if (position > written) {
                maxOf(bytesForMsLocked(rebufferBufferMsLocked()), STARTUP_MIN_BYTES)
            } else {
                startupBytesLocked()
            }
            val startupMinimum = (position + reserve).coerceAtMost(MAX_TRACK_BYTES)
            while (written < startupMinimum && !finished && error == null && !cancelled) changed.await()
            error?.let { throw it }
            if (cancelled) throw TransferCancelled()
            if (finished && written < position)
                throw IOException("El audio temporal terminó antes de la posición solicitada")
            val readable = if (target.isFile) target else partial
            if (!readable.isFile || readable.length() == 0L)
                throw IOException("El archivo temporal de audio no está disponible")
            readers++
            prefetchOnly = false
            readerPositions[reader] = position
            changed.signalAll()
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
            while (written - position < bytesForMsLocked(rebufferBufferMsLocked()) &&
                !finished && error == null && !cancelled) changed.await()
            if (rebufferStartedAt != 0L) {
                totalRebufferMs += SystemClock.elapsedRealtime() - rebufferStartedAt
                rebufferStartedAt = 0L
            }
            error?.let { throw it }
            if (cancelled) throw TransferCancelled()
            readerPositions[reader] = position
            (written - position).coerceAtLeast(0L)
        }

        fun recordWrite(bytes: Int) = lock.withLock {
            written += bytes
            updateSpeedLocked(bytes)
            changed.signalAll()
        }

        fun awaitDownloadPermit(): Boolean = lock.withLock {
            while (shouldThrottleLocked() && !cancelled && error == null) changed.await()
            !cancelled && error == null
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
        resolve: () -> OnlineStream, prioritize: Boolean): Session {
        clearAbandonedSessions()
        val name = key(request)
        if (prioritize) {
            foregroundSessionKey = name
            cancelIdleSessionsExcept(name)
        }
        val session = sessions.compute(name) { _, existing ->
            existing?.let { candidate ->
                candidate.lock.withLock {
                    if (candidate.cancelled || candidate.error != null ||
                        candidate.finished && !candidate.target.isFile && !candidate.partial.isFile) null
                    else {
                        if (prioritize) candidate.prefetchOnly = false
                        candidate
                    }
                }
            } ?: Session(target(context, request), request.durationMs, prefetchOnly = !prioritize)
        }!!
        session.lock.withLock {
            val existingTask = session.transferTask
            if (existingTask == null) {
                // Fill a temporary cache file continuously. Playback opens it
                // after the short startup reserve is ready.
                val task = Runnable {
                    session.lock.withLock { session.transferStarted = true }
                    download(session, resolve)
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
            if (foreground.isFinished()) return true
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
        prioritize: Boolean = true): Uri {
        cached(context, request)?.let { return it }
        acquire(context, request, resolve, prioritize)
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

    internal fun download(session: Session, resolve: () -> OnlineStream,
        createSource: (OnlineStream) -> DataSource = { ExtensionHttpDataSource() }) {
        val directory = session.target.parentFile!!.apply { mkdirs() }
        trim(directory, MAX_CACHE_BYTES - MAX_TRACK_BYTES)
        var source: DataSource? = null
        try {
            var stream = resolve()
            // The source remains on one continuous HTTP response. Publish the
            // normal adaptive reserve instead of waiting for a fixed provider range.
            session.partial.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var retries = 0
                var failuresWithoutProgress = 0
                while (true) {
                    val offset = session.written
                    try {
                        if (!awaitDownloadPermit(session)) throw TransferCancelled()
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
                        while (true) {
                            if (!awaitDownloadPermit(session)) throw TransferCancelled()
                            val count = upstream.read(buffer, 0, buffer.size)
                            if (count == C.RESULT_END_OF_INPUT) break
                            if (count <= 0) continue
                            if (session.written + count > MAX_TRACK_BYTES) throw InvalidAudio("El audio supera el espacio temporal permitido")
                            try { output.write(buffer, 0, count) }
                            catch (error: IOException) { throw InvalidAudio("No se pudo guardar el audio temporal", error) }
                            session.recordWrite(count)
                        }
                        if (session.expected != C.LENGTH_UNSET.toLong() && session.written != session.expected)
                            throw java.io.EOFException("El audio llego incompleto")
                        break
                    } catch (error: IOException) {
                        if (error is TransferCancelled) throw error
                        val http = generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                            .firstOrNull()
                        val retryable = http == null || http.responseCode == 401 || http.responseCode == 403 ||
                            http.responseCode == 408 || http.responseCode == 429 || http.responseCode in 500..599
                        if (error is InvalidAudio || !retryable || retries++ >= MAX_DOWNLOAD_RETRIES || Thread.currentThread().isInterrupted) throw error
                        Log.w(LOG_TAG, "Reintentando audio en ${session.written} bytes; intento $retries/$MAX_DOWNLOAD_RETRIES", error)
                        val failedSource = source
                        source = null
                        runCatching { failedSource?.close() }
                        failuresWithoutProgress = if (session.written == offset) failuresWithoutProgress + 1 else 0
                        // A 401/403 after the first provider block means this
                        // candidate cannot serve the remaining bytes. Ask its
                        // extension for the next candidate, rather than asking
                        // the exact same signed URL again.
                        if (http?.responseCode == 401 || http?.responseCode == 403 || failuresWithoutProgress >= 2) {
                            val replacement: OnlineStream? = runCatching<OnlineStream> {
                                stream.refresh?.invoke() ?: resolve()
                            }.getOrNull()
                            if (replacement != null) {
                                stream = replacement
                                if (session.written == 0L) session.setFirstBlockStartupBytes(stream.chunkSize)
                                failuresWithoutProgress = 0
                            }
                        }
                        Thread.sleep(150L * retries)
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
            trim(directory, MAX_CACHE_BYTES)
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
