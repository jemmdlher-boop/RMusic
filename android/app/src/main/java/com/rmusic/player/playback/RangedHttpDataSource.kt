package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener

/** `Content-Range: bytes start-end/total` of a 206 response; [total] is -1 when the server sends `*`. */
internal data class ContentRange(val start: Long, val end: Long, val total: Long) {
    val length: Long get() = end - start + 1

    companion object {
        private val PATTERN = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE)

        fun parse(headers: Map<String, List<String>>): ContentRange? {
            val value = headers.entries
                .firstOrNull { (key, _) -> key?.equals("Content-Range", ignoreCase = true) == true }
                ?.value?.firstOrNull() ?: return null
            val match = PATTERN.matchEntire(value) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            if (end < start) return null
            val total = match.groupValues[3].let { if (it == "*") -1L else it.toLongOrNull() ?: return null }
            if (total in 0L..end) return null
            return ContentRange(start, end, total)
        }
    }
}

/**
 * Downloads one block of an online song per [open]: `position`/`length` of the DataSpec become a
 * `Range: bytes=start-end` request. This is the transfer the extension engine itself uses for
 * googlevideo (sequential 1 MB ranges), so blocks are served at full speed instead of the paced
 * rate a single long response can get. The caller reads [getResponseHeaders] to confirm the
 * server answered with that exact range; a server that ignores it answers 200 with the whole file.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class RangedHttpDataSource(
    private val upstream: HttpDataSource = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(15_000)
        .createDataSource()
) : DataSource {
    private var opened = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        close()
        val start = dataSpec.position.coerceAtLeast(0L)
        val range = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "bytes=$start-"
            else "bytes=$start-${start + dataSpec.length - 1}"
        val headers = dataSpec.httpRequestHeaders.filterKeys { !it.equals("Range", ignoreCase = true) } + ("Range" to range)
        val length = upstream.open(
            dataSpec.buildUpon()
                .setUri(withoutTransportHints(dataSpec.uri))
                // The range travels in the header above; the HTTP stack must not add its own.
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .setHttpRequestHeaders(headers)
                .build()
        )
        opened = true
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)

    override fun close() {
        try {
            if (opened) upstream.close()
        } finally {
            opened = false
        }
    }
}

/**
 * Google-style links can arrive with `range`/`rn` already in the query. Those would pin every
 * request to the same fixed block, so they are dropped; every signed parameter is kept. A link
 * without them is returned untouched.
 */
internal fun withoutTransportHints(uri: Uri): Uri {
    val names = uri.queryParameterNames
    if (names.none { it.equals("range", ignoreCase = true) || it.equals("rn", ignoreCase = true) }) return uri
    return uri.buildUpon().clearQuery().apply {
        names.forEach { name ->
            if (!name.equals("range", ignoreCase = true) && !name.equals("rn", ignoreCase = true)) {
                uri.getQueryParameters(name).forEach { value -> appendQueryParameter(name, value) }
            }
        }
    }.build()
}

/** Remaining lifetime of a signed link from its `expire` parameter (Unix seconds), if it has one. */
internal fun linkExpiryWallMs(url: String): Long? = runCatching {
    Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()?.times(1000L)
}.getOrNull()
