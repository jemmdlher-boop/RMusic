package com.rmusic.player.engine

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** No server answered: the phone has no working connection. Nothing was refused, so nothing saved is at fault. */
internal class NoConnectionException(host: String, cause: IOException) : IOException("Sin conexión con $host", cause)

/** Small blocking HTTP client for the engine's metadata and link requests (never audio). */
internal object EngineHttp {
    const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val MAX_BODY_BYTES = 8 * 1024 * 1024

    class Response(val code: Int, val body: String, val headers: Map<String, List<String>>) {
        val ok: Boolean get() = code in 200..299
        fun header(name: String): List<String> =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15_000): Response =
        request(url, "GET", headers, null, timeoutMs)

    fun post(url: String, body: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15_000): Response =
        request(url, "POST", headers, body, timeoutMs)

    /**
     * One request with up to two retries. A connection kept open by Android often dies when the
     * phone switches between Wi-Fi and mobile data or wakes up; the first attempt then fails with
     * an I/O error although the network works, and a retry on a new connection succeeds. Spotify
     * and YouTube also answer 429 (too many requests) or 5xx for a moment: those wait and retry.
     * Without any network there is nothing to wait for: it fails at once with [NoConnectionException].
     */
    private fun request(url: String, method: String, headers: Map<String, String>, body: String?, timeoutMs: Int): Response {
        var attempt = 0
        while (true) {
            try {
                val response = once(url, method, headers, body, timeoutMs)
                if ((response.code == 429 || response.code in 500..599) && attempt < 2) {
                    val wait = response.header("Retry-After").firstOrNull()?.trim()?.toLongOrNull()?.times(1000L)
                        ?: (700L * (attempt + 1))
                    android.util.Log.w(TAG, "${java.net.URI(url).host} respondió HTTP ${response.code}; reintento en $wait ms")
                    Thread.sleep(wait.coerceAtMost(4_000L))
                    attempt++
                    continue
                }
                return response
            } catch (error: ResponseTooLarge) {
                throw error
            } catch (error: IOException) {
                if (attempt >= 2 || NetworkMonitor.offline) {
                    android.util.Log.w(TAG, "Sin respuesta de ${java.net.URI(url).host}: ${error.javaClass.simpleName} ${error.message}")
                    throw NoConnectionException(java.net.URI(url).host, error)
                }
                android.util.Log.i(TAG, "Reintentando ${java.net.URI(url).host} tras ${error.javaClass.simpleName}")
                Thread.sleep(350L * (attempt + 1))
                attempt++
            }
        }
    }

    private const val TAG = "RMusicHttp"

    private class ResponseTooLarge : IOException("Respuesta demasiado grande")

    private fun once(url: String, method: String, headers: Map<String, String>, body: String?, timeoutMs: Int): Response {
        require(url.startsWith("https://")) { "Solo se permiten conexiones HTTPS" }
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    if (output.size() > MAX_BODY_BYTES) throw ResponseTooLarge()
                }
                output.toString("UTF-8")
            }.orEmpty()
            val responseHeaders = connection.headerFields.filterKeys { it != null }
            return Response(code, text, responseHeaders)
        } finally {
            connection.disconnect()
        }
    }
}
