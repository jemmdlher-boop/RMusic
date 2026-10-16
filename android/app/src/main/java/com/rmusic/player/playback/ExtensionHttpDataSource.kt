package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.EOFException

/**
 * Opens online audio as one continuous HTTP response.
 *
 * The extension can return Google-style URLs prefilled with `range` and `rn`.
 * Those fields turn a normal stream into a fixed first block and cause a false
 * offline error near one minute. They are transport hints, so this reader drops
 * only them and retains every signed credential and provider header.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ExtensionHttpDataSource(
    private val upstream: HttpDataSource = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(12_000)
        .setReadTimeoutMs(30_000)
        .createDataSource()
) : DataSource {
    /** Kept for instrumentation callers; online playback no longer uses chunks. */
    @Suppress("UNUSED_PARAMETER")
    internal constructor(legacyChunkSize: Long, upstream: HttpDataSource) : this(upstream)

    private var cache: ProgressiveAudioDataSource? = null
    private var opened = false
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)
    override fun getUri(): Uri? = cache?.getUri() ?: upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> =
        cache?.getResponseHeaders() ?: upstream.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        close()
        if (dataSpec.uri.scheme == "rmusic-cache") {
            return ProgressiveAudioDataSource().also { cache = it }.open(dataSpec)
        }

        val start = dataSpec.position.coerceAtLeast(0L)
        val headers = dataSpec.httpRequestHeaders.filterKeys { !it.equals("Range", ignoreCase = true) }
        val responseLength = upstream.open(
            dataSpec.buildUpon()
                .setUri(continuousUri(dataSpec.uri))
                // Do not let the HTTP stack add a Range request. If recovery
                // needs an offset, the prefix is consumed below from the same
                // continuous response.
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .setHttpRequestHeaders(headers)
                .build()
        )
        opened = true
        discardPrefix(start)
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            responseLength != C.LENGTH_UNSET.toLong() -> (responseLength - start).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        return remaining
    }

    private fun continuousUri(uri: Uri): Uri {
        return uri.buildUpon().clearQuery().apply {
            uri.queryParameterNames.forEach { name ->
                if (!name.equals("range", ignoreCase = true) && !name.equals("rn", ignoreCase = true)) {
                    uri.getQueryParameters(name).forEach { value -> appendQueryParameter(name, value) }
                }
            }
        }.build()
    }

    private fun discardPrefix(bytes: Long) {
        var left = bytes
        val discard = ByteArray(32 * 1024)
        while (left > 0L) {
            val count = upstream.read(discard, 0, minOf(discard.size.toLong(), left).toInt())
            if (count == C.RESULT_END_OF_INPUT) {
                throw EOFException("La respuesta de audio terminó antes de la posición solicitada")
            }
            if (count > 0) left -= count
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        cache?.let { return it.read(buffer, offset, length) }
        if (length == 0 || remaining == 0L) return if (length == 0) 0 else C.RESULT_END_OF_INPUT
        val count = upstream.read(
            buffer,
            offset,
            if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        )
        if (count == C.RESULT_END_OF_INPUT) {
            if (remaining != C.LENGTH_UNSET.toLong() && remaining > 0L) {
                throw EOFException("La respuesta continua de audio llegó incompleta")
            }
            return C.RESULT_END_OF_INPUT
        }
        if (count > 0 && remaining != C.LENGTH_UNSET.toLong()) remaining -= count
        return count
    }

    override fun close() {
        try {
            cache?.close()
            if (opened) upstream.close()
        } finally {
            cache = null
            opened = false
            remaining = C.LENGTH_UNSET.toLong()
        }
    }
}
