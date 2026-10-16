package com.rmusic.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Offline HTTP regressions; the fake also enforces Media3's DataSpec.length read limit. */
@RunWith(AndroidJUnit4::class)
class ExtensionHttpDataSourceTest {
    private val block = 64 * 1024
    private val bytes = ByteArray(3 * block + 29) { (it * 31 % 251).toByte() }

    @Test fun ignoredRangeReadsTheEntire200ResponseInOneOpen() {
        for (hasContentLength in listOf(true, false)) {
            val upstream = FakeHttpSource {
                Response(200, if (hasContentLength) mapOf("Content-Length" to listOf("${bytes.size}"))
                    else emptyMap(), bytes)
            }
            val source = ExtensionHttpDataSource(block.toLong(), upstream)

            assertArrayEquals(bytes, readAll(source))
            assertEquals(1, upstream.opens.size)
            assertEquals(C.LENGTH_UNSET.toLong(), upstream.opens.single().length)
        }
    }

    @Test fun rejectedInitialRangeFallsBackToTheCompleteResponse() {
        val upstream = FakeHttpSource { spec ->
            if (spec.httpRequestHeaders.keys.any { it.equals("Range", true) }) {
                Response(403, emptyMap())
            } else {
                Response(200, mapOf("Content-Length" to listOf("${bytes.size}")), bytes)
            }
        }

        assertArrayEquals(bytes, readAll(ExtensionHttpDataSource(block.toLong(), upstream)))
        assertEquals(2, upstream.opens.size)
        assertTrue(upstream.opens.first().httpRequestHeaders.keys.any { it.equals("Range", true) })
        assertTrue(upstream.opens.last().httpRequestHeaders.keys.none { it.equals("Range", true) })
    }

    @Test fun consecutive206ResponsesDoNotLoseOrRepeatBytes() {
        // The provider returns smaller blocks than requested, so advance by the response range.
        val providerBlock = 15_013
        val upstream = FakeHttpSource { rangeResponse(it, maxLength = providerBlock) }
        val source = ExtensionHttpDataSource(block.toLong(), upstream)

        assertArrayEquals(bytes, readAll(source))
        assertEquals((bytes.indices step providerBlock).map { it.toLong() },
            upstream.opens.map { requestedRange(it).first })
    }

    @Test fun fixedSizeTotalInTheFirstBlockDoesNotEndTheSongEarly() {
        // A few extension proxies expose a 1 MB block as Content-Range */1MB
        // even though they accept the following range. The real end is the 416.
        val upstream = FakeHttpSource { spec ->
            val requested = requestedRange(spec)
            if (requested.first == bytes.size.toLong()) {
                Response(416, mapOf("Content-Range" to listOf("bytes */${bytes.size}")))
            } else {
                val last = minOf(requested.last, bytes.size - 1L)
                Response(206, mapOf("Content-Range" to listOf(
                    "bytes ${requested.first}-$last/$block")),
                    bytes.copyOfRange(requested.first.toInt(), last.toInt() + 1))
            }
        }

        assertArrayEquals(bytes, readAll(ExtensionHttpDataSource(block.toLong(), upstream)))
        assertEquals(listOf(0L, block.toLong(), 2L * block, 3L * block, bytes.size.toLong()),
            upstream.opens.map { requestedRange(it).first })
    }

    @Test fun fixedSizeTotalAfterResumingDoesNotFailTheTransfer() {
        // The first signed URL can expire after one block. A replacement URL
        // may again report `/block` even when its returned range starts later.
        val upstream = FakeHttpSource { spec ->
            val requested = requestedRange(spec)
            if (requested.first == bytes.size.toLong()) {
                Response(416, mapOf("Content-Range" to listOf("bytes */${bytes.size}")))
            } else {
                val last = minOf(requested.last, bytes.size - 1L)
                Response(206, mapOf("Content-Range" to listOf(
                    "bytes ${requested.first}-$last/$block")),
                    bytes.copyOfRange(requested.first.toInt(), last.toInt() + 1))
            }
        }

        assertArrayEquals(bytes.copyOfRange(block, bytes.size),
            readAll(ExtensionHttpDataSource(block.toLong(), upstream), dataSpec(position = block.toLong())))
        assertEquals(listOf(block.toLong(), 2L * block, 3L * block, bytes.size.toLong()),
            upstream.opens.map { requestedRange(it).first })
    }

    @Test fun unknownTotalEndsOnlyAtAnExact416Boundary() {
        val upstream = FakeHttpSource { spec ->
            if (requestedRange(spec).first == bytes.size.toLong()) {
                Response(416, mapOf("content-range" to listOf("bytes */${bytes.size}")))
            } else rangeResponse(spec, knownTotal = false)
        }
        val source = ExtensionHttpDataSource(block.toLong(), upstream)

        assertArrayEquals(bytes, readAll(source))
        assertEquals(listOf(0L, block.toLong(), 2L * block, 3L * block, bytes.size.toLong()),
            upstream.opens.map { requestedRange(it).first })
    }

    @Test fun unknownTotalDoesNotConvertOther416ResponsesToEof() {
        for (contentRange in listOf(null, "bytes */*", "invalid", "bytes */${bytes.size - 1}",
            "bytes */${bytes.size + 1}")) {
            val upstream = FakeHttpSource { spec ->
                if (requestedRange(spec).first == bytes.size.toLong()) {
                    Response(416, contentRange?.let { mapOf("Content-Range" to listOf(it)) } ?: emptyMap())
                } else rangeResponse(spec, knownTotal = false)
            }

            val error = expectIoFailure {
                readAll(ExtensionHttpDataSource(block.toLong(), upstream))
            }
            assertTrue("Unexpected error for $contentRange", error is HttpDataSource.InvalidResponseCodeException)
            assertEquals(416, (error as HttpDataSource.InvalidResponseCodeException).responseCode)
        }
    }

    @Test fun rangeMustMatchTheRequestedPositionAndValidBounds() {
        for (contentRange in listOf(null, "invalid", "bytes 1-65535/${bytes.size}",
            "bytes 0-${bytes.size}/${bytes.size}")) {
            val upstream = FakeHttpSource {
                Response(206, contentRange?.let { mapOf("Content-Range" to listOf(it)) } ?: emptyMap(), bytes)
            }
            expectIoFailure { readAll(ExtensionHttpDataSource(block.toLong(), upstream)) }
        }
        val reversed = FakeHttpSource {
            Response(206, mapOf("Content-Range" to listOf("bytes 100-99/${bytes.size}")), bytes)
        }
        expectIoFailure { readAll(ExtensionHttpDataSource(block.toLong(), reversed), dataSpec(position = 100)) }
    }

    @Test fun changedTotalAndTruncatedBlocksFail() {
        val changed = FakeHttpSource { spec ->
            val response = rangeResponse(spec)
            if (requestedRange(spec).first == 0L) response else response.copy(headers =
                response.headers.mapValues { (_, values) -> values.map { it.replace("/${bytes.size}", "/${bytes.size + 1}") } })
        }
        expectIoFailure { readAll(ExtensionHttpDataSource(block.toLong(), changed)) }

        val truncated = FakeHttpSource { spec ->
            rangeResponse(spec).let { it.copy(body = it.body.copyOf(it.body.size - 1)) }
        }
        expectIoFailure { readAll(ExtensionHttpDataSource(block.toLong(), truncated)) }
    }

    @Test fun boundedRequestKeepsItsPositionLengthAndOtherHeadersAcrossRanges() {
        val start = 12_345
        val length = block + 137
        val spec = dataSpec(start.toLong(), length.toLong()).buildUpon()
            .setHttpRequestHeaders(mapOf("X-Test" to "preserved", "range" to "bytes=0-1")).build()
        val upstream = FakeHttpSource { rangeResponse(it) }
        val source = ExtensionHttpDataSource(block.toLong(), upstream)

        assertArrayEquals(bytes.copyOfRange(start, start + length), readAll(source, spec))
        assertEquals(listOf(start.toLong(), start + block.toLong()), upstream.opens.map { requestedRange(it).first })
        assertEquals((start + length - 1).toLong(), requestedRange(upstream.opens.last()).last)
        assertTrue(upstream.opens.all { it.httpRequestHeaders["X-Test"] == "preserved" })
        assertTrue(upstream.opens.all { it.httpRequestHeaders.keys.count { key -> key.equals("Range", true) } == 1 })
    }

    @Test fun ignoredRangeStillRespectsABoundedLengthAtZero() {
        val length = block + 173
        val upstream = FakeHttpSource { Response(200, mapOf("Content-Length" to listOf("${bytes.size}")), bytes) }

        assertArrayEquals(bytes.copyOf(length), readAll(ExtensionHttpDataSource(block.toLong(), upstream),
            dataSpec(length = length.toLong())))
        assertEquals(1, upstream.opens.size)
    }

    @Test fun ignoredRangeAtANonzeroPositionContinuesBySkippingTheCachedPrefix() {
        val upstream = FakeHttpSource { Response(200, mapOf("Content-Length" to listOf("${bytes.size}")), bytes) }
        val position = 127

        assertArrayEquals(bytes.copyOfRange(position, bytes.size),
            readAll(ExtensionHttpDataSource(block.toLong(), upstream), dataSpec(position = position.toLong())))
        assertEquals(1, upstream.opens.size)
        assertEquals(position.toLong(), requestedRange(upstream.opens.single()).first)
    }

    private fun dataSpec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): DataSpec =
        DataSpec.Builder().setUri("https://example.invalid/audio").setPosition(position).setLength(length).build()

    private fun readAll(source: DataSource, spec: DataSpec = dataSpec()): ByteArray {
        try {
            source.open(spec)
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8_199)
            while (true) {
                val count = source.read(buffer, 3, buffer.size - 3)
                if (count == C.RESULT_END_OF_INPUT) return result.toByteArray()
                assertTrue("A nonempty read must make progress", count > 0)
                result.write(buffer, 3, count)
                assertTrue("Response repeated beyond the resource length", result.size() <= bytes.size)
            }
        } finally {
            source.close()
        }
    }

    private fun expectIoFailure(action: () -> Unit): IOException {
        try {
            action()
        } catch (error: IOException) {
            return error
        }
        throw AssertionError("Expected an IOException")
    }

    private fun requestedRange(spec: DataSpec): LongRange {
        val header = spec.httpRequestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value
        if (header != null) {
            val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(header))
            return match.groupValues[1].toLong()..match.groupValues[2].toLong()
        }
        val length = if (spec.length == C.LENGTH_UNSET.toLong()) bytes.size.toLong() else spec.length
        return spec.position..(spec.position + length - 1)
    }

    private fun rangeResponse(spec: DataSpec, knownTotal: Boolean = true, maxLength: Int = block): Response {
        val requested = requestedRange(spec)
        require(requested.first < bytes.size) { "Unexpected request past the known end: $requested" }
        val last = minOf(requested.last, requested.first + maxLength - 1, bytes.size - 1L)
        val total = if (knownTotal) "${bytes.size}" else "*"
        return Response(206, mapOf("Content-Range" to listOf("bytes ${requested.first}-$last/$total")),
            bytes.copyOfRange(requested.first.toInt(), last.toInt() + 1))
    }

    private data class Response(val code: Int, val headers: Map<String, List<String>>, val body: ByteArray = byteArrayOf())

    private class FakeHttpSource(private val respond: (DataSpec) -> Response) : HttpDataSource {
        val opens = mutableListOf<DataSpec>()
        private var response: Response? = null
        private var uri: Uri? = null
        private var position = 0
        private var limit = 0

        override fun addTransferListener(listener: TransferListener) = Unit
        override fun setRequestProperty(name: String, value: String) = Unit
        override fun clearRequestProperty(name: String) = Unit
        override fun clearAllRequestProperties() = Unit
        override fun getUri(): Uri? = uri
        override fun getResponseCode(): Int = response?.code ?: -1
        override fun getResponseHeaders(): Map<String, List<String>> = response?.headers ?: emptyMap()

        override fun open(dataSpec: DataSpec): Long {
            opens.add(dataSpec)
            uri = dataSpec.uri
            val next = respond(dataSpec)
            response = next
            if (next.code !in 200..299) throw HttpDataSource.InvalidResponseCodeException(
                next.code, "Simulated HTTP response", null, next.headers, dataSpec, next.body)
            position = if (next.code == 200) dataSpec.position.toInt() else 0
            // DefaultHttpDataSource stops at DataSpec.length even when HTTP 200 contains more bytes.
            limit = if (dataSpec.length == C.LENGTH_UNSET.toLong()) next.body.size
                else minOf(next.body.size.toLong(), position + dataSpec.length).toInt()
            return if (dataSpec.length == C.LENGTH_UNSET.toLong()) (limit - position).toLong() else dataSpec.length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position >= limit) return C.RESULT_END_OF_INPUT
            val count = minOf(length, limit - position, 4_093)
            requireNotNull(response).body.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun close() { response = null }
    }
}
