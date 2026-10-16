package com.rmusic.player

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import gobackend.Gobackend
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.ReturnCode

internal object ExtensionRuntime {
    // Version of the embedded upstream engine, independent of RMusic's version.
    const val ENGINE_VERSION = "4.9.6"
    const val DEFAULT_PROVIDER = "rmusic-spotify-youtube"
    fun isSpotifySource(source: String) = source == DEFAULT_PROVIDER || source == "spotify-web"
    private fun currentSource(source: String) = if (source == "spotify-web") DEFAULT_PROVIDER else source
    private var ready = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val events = MutableStateFlow("")
    val revision = MutableStateFlow(0)
    @Synchronized fun initialize(context: Context) {
        if (ready) return
        val root = File(context.noBackupFilesDir, "extension-engine").apply { mkdirs() }
        val packages = File(root, "packages").apply { mkdirs() }
        Gobackend.setExtensionStorageMasterKey(masterKey(context))
        Gobackend.setAppVersion(ENGINE_VERSION)
        Gobackend.initExtensionSystem(packages.absolutePath, File(root, "data").apply { mkdirs() }.absolutePath)
        val result = JSONObject(Gobackend.loadExtensionsFromDir(packages.absolutePath))
        val errors = result.optJSONArray("errors")
        if (errors != null && errors.length() > 0) events.value = "Algunas extensiones no pudieron iniciarse: $errors"
        BundledExtensionMigration.apply(context)
        applyDownloadNetworkSettings(context)
        ready = true
        scope.launch {
            while (isActive) {
                try {
                    val commands = JSONArray(Gobackend.waitForPendingFFmpegCommandsJSON(5000))
                    for (i in 0 until commands.length()) {
                        val command = commands.getJSONObject(i)
                        val id = command.getString("command_id")
                        try {
                            val args = command.getJSONArray("arguments")
                            val session = FFmpegKit.executeWithArguments(Array(args.length()) { args.getString(it) })
                            val success = ReturnCode.isSuccess(session.returnCode)
                            Gobackend.setFFmpegCommandResultByID(id, success, "", if (success) "" else "No se pudo convertir el audio")
                        } catch (_: Exception) {
                            Gobackend.setFFmpegCommandResultByID(id, false, "", "Falló la conversión de audio")
                        }
                    }
                } catch (_: Exception) { delay(5000) }
            }
        }
    }
    fun installed(context: Context): List<JSONObject> {
        initialize(context)
        val items = JSONArray(Gobackend.getInstalledExtensions())
        return (0 until items.length()).map { items.getJSONObject(it) }
    }
    fun searchOptions(provider: JSONObject, limit: Int): String {
        val filters = provider.optJSONObject("search_behavior")?.optJSONArray("filters") ?: JSONArray()
        val songFilter = (0 until filters.length()).map { filters.getJSONObject(it).optString("id") }
            .firstOrNull { it in setOf("track", "tracks", "song", "songs") }
        return JSONObject().put("limit", limit).apply { if (songFilter != null) put("filter", songFilter) }.toString()
    }
    fun downloadRequest(provider: String, source: String, track: JSONObject, quality: String, directory: File, itemId: String): JSONObject =
        JSONObject().put("contract_version", 1).put("service", if (isSpotifySource(source)) DEFAULT_PROVIDER else provider).put("source", currentSource(source))
            .put("download_provider", if (isSpotifySource(source)) DEFAULT_PROVIDER else provider).put("provider_track_id", track.getString("id"))
            .put("spotify_id", if (isSpotifySource(source)) track.getString("id") else track.optString("spotify_id"))
            .put("deezer_id", if (source == "deezer") track.getString("id") else track.optString("deezer_id"))
            .put("tidal_id", if (source == "tidal-web") track.getString("id") else track.optString("tidal_id"))
            .put("qobuz_id", if (source == "qobuz-web") track.getString("id") else track.optString("qobuz_id"))
            .put("track_name", track.optString("name")).put("artist_name", track.optString("artists"))
            .put("album_name", track.optString("album_name")).put("isrc", track.optString("isrc"))
            .put("cover_url", DownloadArtwork.coverUrl(track))
            .put("duration_ms", track.optLong("duration_ms")).put("item_id", itemId)
            .put("output_dir", directory.absolutePath).put("quality", quality)
            .put("use_extensions", true).put("use_fallback", false).put("filename_format", "{title}")

    fun streamRequest(source: String, track: JSONObject): JSONObject =
        JSONObject().put("source", currentSource(source)).put("provider_track_id", track.getString("id"))
            .put("spotify_id", if (isSpotifySource(source)) track.getString("id") else track.optString("spotify_id"))
            .put("deezer_id", if (source == "deezer") track.getString("id") else track.optString("deezer_id"))
            .put("tidal_id", if (source == "tidal-web") track.getString("id") else track.optString("tidal_id"))
            .put("qobuz_id", if (source == "qobuz-web") track.getString("id") else track.optString("qobuz_id"))
            .put("track_name", track.optString("name")).put("artist_name", track.optString("artists"))
            .put("album_name", track.optString("album_name")).put("isrc", track.optString("isrc"))
            .put("duration_ms", track.optLong("duration_ms"))

    fun streamProviders(context: Context, source: String): List<JSONObject> = installed(context)
        .filter { it.optBoolean("enabled") && it.optBoolean("has_download_provider") && it.optString("status") != "error" }
        .sortedBy { provider -> when (provider.optString("id")) {
            DEFAULT_PROVIDER -> 0
            source -> 1
            else -> 2
        } }
    fun findTrack(context: Context, title: String, artist: String): Pair<String, JSONObject>? {
        val query = "$title $artist".trim()
        val normalizedTitle = title.normalizeMatch()
        val providers = installed(context).filter { it.optBoolean("enabled") && it.optBoolean("has_metadata_provider") }
            .sortedBy { if (it.optString("id") == DEFAULT_PROVIDER) 0 else 1 }
        for (provider in providers) {
            val id = provider.optString("id")
            val items = runCatching {
                val raw = Gobackend.customSearchWithExtensionJSONWithRequestID(
                    id, query, searchOptions(provider, 12), java.util.UUID.randomUUID().toString())
                DownloadSearch.items(JSONArray(raw))
            }.getOrNull().orEmpty().filter { it.optString("item_type", it.optString("type", "track")) == "track" }
            val match = items.firstOrNull { it.optString("name").normalizeMatch() == normalizedTitle } ?: items.firstOrNull()
            if (match != null) return id to match
        }
        return null
    }
    private fun String.normalizeMatch(): String = java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    fun install(context: Context, path: File, id: String) {
        val exists = installed(context).any { it.getString("id") == id }
        val version = java.util.zip.ZipFile(path).use { zip ->
            zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { JSONObject(it.readText()).getString("version") }
        }
        if (!exists) Gobackend.loadExtensionFromPath(path.absolutePath)
        else if (installed(context).first { it.getString("id") == id }.optString("version") != version)
            Gobackend.upgradeExtensionFromPath(path.absolutePath)
        Gobackend.setExtensionEnabledByID(id, true)
        val loaded = installed(context).first { it.getString("id") == id }
        check(loaded.optBoolean("enabled") && loaded.optString("status") != "error") {
            loaded.optString("error_message", "No se pudo iniciar la extensión")
        }
        applyDownloadNetworkSettings(context)
        revision.value++
    }
    fun enable(context: Context, id: String, enabled: Boolean) {
        initialize(context); Gobackend.setExtensionEnabledByID(id, enabled); applyDownloadNetworkSettings(context); revision.value++
    }
    fun remove(context: Context, id: String) {
        initialize(context); Gobackend.removeExtensionByID(id); applyDownloadNetworkSettings(context); revision.value++
    }
    fun lyrics(context: Context, song: com.rmusic.player.data.Song): com.rmusic.player.data.Lyrics? {
        val providers = installed(context).filter { it.optBoolean("enabled") && it.optBoolean("has_lyrics_provider") }
        if (providers.isEmpty()) return null
        Gobackend.setLyricsProvidersJSON(JSONArray(providers.map { "extension:${it.getString("id")}" }).toString())
        val response = JSONObject(Gobackend.getLyricsLRCWithSource("", song.title, song.artist, "", song.duration))
        val lrc = response.optString("lyrics")
        if (lrc.isBlank() || response.optBoolean("instrumental")) return null
        val lines = com.rmusic.player.data.LyricsRepository.parse(lrc)
        return com.rmusic.player.data.Lyrics(plain = if (lines.isEmpty()) lrc else lines.joinToString("\n") { it.text }, lines = lines, source = response.optString("source"))
    }
    fun callback(context: Context, uri: Uri) {
        if (uri.scheme != "spotiflac" || uri.host !in setOf("session-grant", "callback", "spotify-callback")) return
        scope.launch {
            try {
                initialize(context)
                val state = uri.getQueryParameter("state").orEmpty()
                require(state.isNotBlank())
                val grant = uri.host == "session-grant"
                val code = (if (grant) uri.getQueryParameter("grant") ?: uri.getQueryParameter("code") else uri.getQueryParameter("code")).orEmpty()
                require(code.isNotBlank())
                val id = if (grant) Gobackend.resolveExtensionCallbackState(state) else Gobackend.consumeExtensionCallbackState(state)
                if (grant) Gobackend.setExtensionSessionGrantByID(id, code) else Gobackend.setExtensionAuthCodeByID(id, code)
                val result = JSONObject(Gobackend.invokeExtensionActionJSON(id, if (grant) "completeGrant" else "completeSpotifyLogin"))
                check(result.optBoolean("success"))
                events.value = "Verificación completada. Puedes reintentar la descarga."
            } catch (_: Exception) { events.value = "No se completó la verificación. Solicítala de nuevo desde el proveedor." }
        }
    }
    private fun masterKey(context: Context): String {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "rmusic.extensions.storage"
        val key = (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
        val file = File(context.noBackupFilesDir, "extension-storage-key")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val secret = if (file.exists()) {
            val bytes = file.readBytes()
            require(bytes.size >= 28)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.doFinal(bytes.copyOfRange(12, bytes.size))
        } else {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val atomic = android.util.AtomicFile(file)
            val stream = atomic.startWrite()
            try { stream.write(cipher.iv + cipher.doFinal(bytes)); atomic.finishWrite(stream) }
            catch (e: Exception) { atomic.failWrite(stream); throw e }
            bytes
        }
        return Base64.encodeToString(secret, Base64.NO_WRAP)
    }
}
