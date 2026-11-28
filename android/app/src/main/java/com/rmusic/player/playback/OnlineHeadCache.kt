package com.rmusic.player.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.util.Properties
import java.util.UUID

/**
 * The first block of the songs the user is most likely to play, kept on the phone as Spotify
 * does. A tap on one of them starts playback from these bytes at once, and the download simply
 * continues with the next block.
 *
 * Every head keeps the exact link (URL + headers) and the file's total size it came from: the
 * download continues on that same link, and a renewed link is only accepted when it reports the
 * same size, so bytes from two different files are never joined. Heads survive app restarts until
 * their link expires.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object OnlineHeadCache {
    private const val LOG_TAG = "RMusicOnline"
    // The first block of a stream: about 12–16 s at the bitrates the providers serve, enough to
    // play while the next block (or, if the link expired, a new link) arrives.
    const val HEAD_BYTES = 256 * 1024
    private const val DIRECTORY = "online-heads-v1"
    private const val MAX_ENTRIES = 40
    private const val DEFAULT_LIFETIME_MS = 30L * 60L * 1000L
    private const val MAX_LIFETIME_MS = 5L * 60L * 60L * 1000L
    private const val EXPIRY_MARGIN_MS = 10L * 60L * 1000L
    private const val MIN_REMAINING_MS = 60_000L

    data class Head(
        val key: String,
        val file: File,
        val url: String,
        val headers: Map<String, String>,
        val total: Long,
        val length: Long,
        val createdAt: Long,
        val expiresAt: Long
    )

    private val index = LinkedHashMap<String, Head>()
    private var loadedFrom: File? = null

    /** Reads the saved heads ahead of time, so the first tap never waits for the disk. */
    fun preload(context: Context) { runCatching { ensureLoaded(context) } }

    @Synchronized fun has(context: Context, key: String): Boolean {
        val directory = ensureLoaded(context)
        val head = index[key] ?: return false
        if (head.expiresAt > System.currentTimeMillis() + MIN_REMAINING_MS && head.file.isFile) return true
        index.remove(key)
        delete(directory, head)
        return false
    }

    /**
     * Hands the head of [key] over to a playback session. The file is renamed to a name of its
     * own first, so a background fetch of the same song can never replace it while it is moved.
     */
    @Synchronized fun take(context: Context, key: String): Head? {
        val directory = ensureLoaded(context)
        val head = index.remove(key) ?: return null
        File(directory, "$key.meta").delete()
        if (head.expiresAt <= System.currentTimeMillis() + MIN_REMAINING_MS || !head.file.isFile) {
            head.file.delete()
            return null
        }
        val claimed = File(directory, "$key.${UUID.randomUUID()}.claimed")
        if (!head.file.renameTo(claimed)) {
            head.file.delete()
            return null
        }
        return head.copy(file = claimed)
    }

    /** Downloads the first block of [stream] and keeps it for a later tap. */
    fun fetch(
        context: Context,
        key: String,
        stream: OnlineStream,
        createSource: (OnlineStream) -> DataSource = { RangedHttpDataSource() }
    ): Boolean {
        val directory = ensureLoaded(context)
        if (has(context, key)) return true
        val source = createSource(stream)
        val temp = File(directory, "$key.${UUID.randomUUID()}.tmp")
        try {
            source.open(DataSpec.Builder().setUri(Uri.parse(stream.url)).setPosition(0L)
                .setLength(HEAD_BYTES.toLong()).setHttpRequestHeaders(stream.headers).build())
            // Only a real range answer tells the file's total size, which is what later allows a
            // renewed link to be checked against these bytes.
            val range = ContentRange.parse(source.responseHeaders)
            if (range == null || range.start != 0L || range.total <= 0L) return false
            val wanted = minOf(range.length, HEAD_BYTES.toLong())
            var written = 0L
            temp.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                while (written < wanted) {
                    val count = source.read(buffer, 0, minOf(buffer.size.toLong(), wanted - written).toInt())
                    if (count == C.RESULT_END_OF_INPUT) break
                    if (count > 0) {
                        output.write(buffer, 0, count)
                        written += count
                    }
                }
            }
            if (written != wanted) return false
            val now = System.currentTimeMillis()
            val expiry = linkExpiryWallMs(stream.url)?.let { it - EXPIRY_MARGIN_MS } ?: (now + DEFAULT_LIFETIME_MS)
            val expiresAt = minOf(expiry, now + MAX_LIFETIME_MS)
            if (expiresAt <= now + MIN_REMAINING_MS) return false
            store(directory, Head(key, File(directory, "$key.head"), stream.url, stream.headers,
                range.total, written, now, expiresAt), temp)
            Log.i(LOG_TAG, "Inicio precargado: ${written / 1024} KB")
            return true
        } finally {
            runCatching { source.close() }
            temp.delete()
        }
    }

    @Synchronized private fun store(directory: File, head: Head, temp: File) {
        index.remove(head.key)
        if (!temp.renameTo(head.file)) return
        runCatching { writeMeta(directory, head) }.onFailure {
            head.file.delete()
            return
        }
        index[head.key] = head
        while (index.size > MAX_ENTRIES) {
            val oldest = index.keys.first()
            index.remove(oldest)?.let { delete(directory, it) }
        }
    }

    @Synchronized private fun ensureLoaded(context: Context): File {
        val directory = File(context.cacheDir, DIRECTORY)
        if (loadedFrom == directory) return directory
        index.clear()
        directory.mkdirs()
        val now = System.currentTimeMillis()
        directory.listFiles { file -> file.name.endsWith(".meta") }.orEmpty()
            .mapNotNull { meta ->
                val key = meta.name.removeSuffix(".meta")
                val head = runCatching { readMeta(directory, key, meta) }.getOrNull()
                if (head == null || head.expiresAt <= now + MIN_REMAINING_MS ||
                    !head.file.isFile || head.file.length() != head.length) {
                    meta.delete()
                    File(directory, "$key.head").delete()
                    null
                } else head
            }
            .sortedBy { it.createdAt }
            .forEach { index[it.key] = it }
        // Leftovers of an interrupted fetch or of a session that never started.
        directory.listFiles().orEmpty().forEach { file ->
            val keep = file.name.endsWith(".meta") ||
                (file.name.endsWith(".head") && file.name.removeSuffix(".head") in index)
            if (!keep) file.delete()
        }
        loadedFrom = directory
        return directory
    }

    private fun delete(directory: File, head: Head) {
        head.file.delete()
        File(directory, "${head.key}.meta").delete()
    }

    private fun writeMeta(directory: File, head: Head) {
        val properties = Properties()
        properties["url"] = head.url
        properties["total"] = head.total.toString()
        properties["length"] = head.length.toString()
        properties["createdAt"] = head.createdAt.toString()
        properties["expiresAt"] = head.expiresAt.toString()
        head.headers.forEach { (name, value) -> properties["header.$name"] = value }
        val temp = File(directory, "${head.key}.${UUID.randomUUID()}.tmp")
        try {
            temp.outputStream().use { properties.store(it, null) }
            if (!temp.renameTo(File(directory, "${head.key}.meta"))) error("No se pudo guardar el inicio")
        } finally {
            temp.delete()
        }
    }

    private fun readMeta(directory: File, key: String, meta: File): Head {
        val properties = Properties().apply { meta.inputStream().use { load(it) } }
        val headers = properties.stringPropertyNames()
            .filter { it.startsWith("header.") }
            .associate { it.removePrefix("header.") to properties.getProperty(it) }
        return Head(
            key = key,
            file = File(directory, "$key.head"),
            url = properties.getProperty("url") ?: error("Sin enlace"),
            headers = headers,
            total = properties.getProperty("total").toLong(),
            length = properties.getProperty("length").toLong(),
            createdAt = properties.getProperty("createdAt").toLong(),
            expiresAt = properties.getProperty("expiresAt").toLong()
        )
    }
}
