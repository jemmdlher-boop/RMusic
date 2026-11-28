package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.concurrent.withLock

/** Exposes a growing temporary cache file to Media3 after a short safety reserve. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ProgressiveAudioDataSource(
    private val findSession: (Uri) -> OnlineTrackCache.Session = OnlineTrackCache::session
) : DataSource {
    private var session: OnlineTrackCache.Session? = null
    private var file: RandomAccessFile? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private val reader = Any()

    override fun addTransferListener(listener: TransferListener) = Unit
    override fun getUri(): Uri? = uri
    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun open(dataSpec: DataSpec): Long {
        close()
        val current = findSession(dataSpec.uri)
        // Start after the cache has a time-based playback reserve. The worker
        // continues downloading later bytes while this data source is read.
        val cachedFile = current.awaitPlaybackBufferAndAcquireReader(reader, dataSpec.position)
        var openedFile: RandomAccessFile? = null
        try {
            openedFile = RandomAccessFile(cachedFile, "r")
            openedFile.seek(dataSpec.position)
            file = openedFile
            session = current
            uri = dataSpec.uri
            position = dataSpec.position
            remaining = dataSpec.length
            return if (remaining != C.LENGTH_UNSET.toLong()) remaining else current.lock.withLock {
                if (current.expected != C.LENGTH_UNSET.toLong())
                    (current.expected - position).coerceAtLeast(0L)
                else if (current.finished) (current.written - position).coerceAtLeast(0L)
                // A prefix is not the length of a song. Media3 must keep reading
                // the growing file until the download actually reaches EOF.
                else C.LENGTH_UNSET.toLong()
            }
        } catch (error: Exception) {
            runCatching { openedFile?.close() }
            file = null
            session = null
            uri = null
            OnlineTrackCache.releaseReader(current, reader)
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val current = session ?: throw IOException("Audio no abierto")
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        // Only the bytes saved without a gap from here: after a seek the file has holes.
        var available = current.lock.withLock { current.availableFromLocked(position) }
        if (available == 0L) available = current.awaitRebuffer(reader, position)
        if (available == 0L) return C.RESULT_END_OF_INPUT
        val count = file!!.read(buffer, offset, minOf(length.toLong(), available,
            if (remaining == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else remaining).toInt())
        if (count < 0) throw IOException("El audio temporal se interrumpio")
        position += count
        current.updateReaderPosition(reader, position)
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= count
        return count
    }

    override fun close() {
        try {
            file?.close()
        } finally {
            file = null
            session?.let { OnlineTrackCache.releaseReader(it, reader) }
            session = null
            uri = null
        }
    }
}
