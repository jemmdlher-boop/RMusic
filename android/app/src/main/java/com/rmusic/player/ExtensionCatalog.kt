package com.rmusic.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal data class CatalogExtension(val id: String, val name: String, val version: String, val description: String, val url: String, val sha256: String) {
    // The embedded engine checks version and feature requirements at installation.
    val compatible: Boolean get() = id == ExtensionPackages.BUNDLED_ID
}
internal data class CatalogState(val items: List<CatalogExtension> = emptyList(), val installed: Map<String, String> = emptyMap(),
    val enabled: Set<String> = emptySet(), val loading: Boolean = false, val busy: String? = null, val message: String = "")

internal object ExtensionPackages {
    const val BUNDLED_ID = "rmusic-spotify-youtube"
    private const val ROOT = "https://raw.githubusercontent.com/jemmdlher-boop/RMusic/main/"

    fun bundled(context: android.content.Context): List<CatalogExtension> =
        context.assets.open("extension_repository/registry.json").use { parseRegistry(it.readBytes()) }
    fun parseRegistry(bytes: ByteArray): List<CatalogExtension> {
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        check(root.optInt("version") == 1) { "Versión de catálogo no compatible" }
        val entries = root.getJSONArray("extensions")
        check(entries.length() <= 200) { "Catálogo demasiado grande" }
        return (0 until entries.length()).map { entries.getJSONObject(it) }.map {
            val id = it.getString("id"); val hash = it.getString("sha256").lowercase()
            require(id.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")) && hash.matches(Regex("[0-9a-f]{64}"))) { "Entrada de catálogo no válida" }
            val url = it.getString("download_url")
            require(id == BUNDLED_ID && url == ROOT + "$BUNDLED_ID.sflx") { "Enlace de extensión no permitido" }
            CatalogExtension(id, it.getString("display_name"), it.getString("version"), it.optString("description"), url, hash)
        }.also { require(it.map { entry -> entry.id }.distinct().size == it.size) { "Identificadores duplicados" } }
    }
    fun verify(item: CatalogExtension, bytes: ByteArray) {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(hash == item.sha256) { "El paquete no coincide con la huella SHA-256 del catálogo" }
        var manifest: JSONObject? = null; var script = false; var expanded = 0
        val names = mutableSetOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(names.add(entry.name) && names.size <= 100) { "Paquete con entradas no válidas" }
                require(!entry.name.startsWith("/") && !entry.name.contains("\\") && entry.name.split('/').none { it == ".." } && !entry.name.contains(':')) { "Ruta de paquete no válida" }
                val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) {
                    val count = zip.read(buffer); if (count < 0) break
                    expanded += count; check(expanded <= 12_000_000) { "Paquete descomprimido demasiado grande" }
                    if (entry.name == "manifest.json") {
                        check(output.size() + count <= 256_000) { "Manifiesto demasiado grande" }; output.write(buffer,0,count)
                    }
                }
                if (entry.name == "manifest.json") manifest = JSONObject(output.toString("UTF-8"))
                if (entry.name == "index.js") script = true
            }
        }
        val data = manifest ?: error("Falta el manifiesto de la extensión")
        check(script && data.optString("name") == item.id && data.optString("version") == item.version) { "La identidad del paquete no coincide con el catálogo" }
    }
}

internal class ExtensionCatalogViewModel(application: Application) : AndroidViewModel(application) {
    private val directory = File(application.filesDir, "extensions").apply { mkdirs() }
    private val mutable = MutableStateFlow(CatalogState())
    val state = mutable.asStateFlow()
    init {
        viewModelScope.launch {
            reloadInstalled()
            val local = withContext(Dispatchers.IO) { localCatalog() }
            mutable.value = mutable.value.copy(items = local)
        }
    }
    private fun localCatalog(): List<CatalogExtension> {
        return ExtensionPackages.bundled(getApplication())
    }
    private fun packageBytes(item: CatalogExtension): ByteArray {
        return run {
            val name = URI(item.url).path.substringAfterLast('/')
            require(name.matches(Regex("[a-z0-9-]+\\.sflx")))
            getApplication<Application>().assets.open("extension_repository/$name").use { it.readBytes() }
                .also { ExtensionPackages.verify(item, it) }
        }
    }
    private suspend fun reloadInstalled() {
        try {
            val items = withContext(Dispatchers.IO) { ExtensionRuntime.installed(getApplication()) }
            mutable.value = mutable.value.copy(installed = items.associate { it.getString("id") to it.getString("version") }, enabled = items.filter { it.optBoolean("enabled") }.map { it.getString("id") }.toSet())
        } catch (e: Exception) { mutable.value = mutable.value.copy(message = e.message ?: "No se pudo iniciar el motor") }
    }
    fun enable(item: CatalogExtension, enabled: Boolean) = viewModelScope.launch {
        if (mutable.value.busy != null) return@launch
        mutable.value = mutable.value.copy(busy = item.id)
        try { withContext(Dispatchers.IO) { ExtensionRuntime.enable(getApplication(), item.id, enabled) }; reloadInstalled() }
        catch (e: Exception) { mutable.value = mutable.value.copy(message = e.message ?: "No se pudo cambiar el proveedor") }
        finally { mutable.value = mutable.value.copy(busy = null) }
    }
    fun refresh() {
        if (mutable.value.loading || mutable.value.busy != null) return
        viewModelScope.launch {
            mutable.value = mutable.value.copy(loading = true, message = "")
            try {
                val items = withContext(Dispatchers.IO) {
                    localCatalog()
                }
                mutable.value = mutable.value.copy(items = items, loading = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutable.value = mutable.value.copy(loading = false, message = e.message ?: "No se pudo cargar la extensión incluida")
            }
        }
    }
    fun install(item: CatalogExtension) {
        if (mutable.value.busy != null || !item.compatible) return
        viewModelScope.launch {
            mutable.value = mutable.value.copy(busy = item.id, message = "")
            try {
                withContext(Dispatchers.IO) {
                    val bytes = packageBytes(item)
                    ExtensionPackages.verify(item, bytes)
                    val archive = android.util.AtomicFile(File(directory, "${item.id}.sflx"))
                    val stream = archive.startWrite()
                    try { stream.write(bytes); archive.finishWrite(stream) } catch (e: Exception) { archive.failWrite(stream); throw e }
                    ExtensionRuntime.install(getApplication(), File(directory, "${item.id}.sflx"), item.id)
                    File(directory, "${item.id}.json").writeText(JSONObject().put("id", item.id).put("version", item.version).put("sha256", item.sha256).toString())
                }
                reloadInstalled()
                mutable.value = mutable.value.copy(message = "${item.name} instalada. Proveedor activado.")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.value = mutable.value.copy(message = e.message ?: "No se pudo instalar") }
            finally { mutable.value = mutable.value.copy(busy = null) }
        }
    }
    fun uninstall(item: CatalogExtension) {
        if (mutable.value.busy != null) return
        viewModelScope.launch {
            mutable.value = mutable.value.copy(busy = item.id)
            try {
                withContext(Dispatchers.IO) {
                    ExtensionRuntime.remove(getApplication(), item.id)
                    for (suffix in listOf(".json", ".sflx", ".sflx.bak")) {
                        val file = File(directory, item.id + suffix)
                        check(!file.exists() || file.delete()) { "No se pudo eliminar el paquete" }
                    }
                }
                reloadInstalled()
                mutable.value = mutable.value.copy(message = "Extensión eliminada y proveedor desactivado. Tus canciones se conservan.")
            } catch (e: Exception) { mutable.value = mutable.value.copy(message = e.message ?: "No se pudo desinstalar") }
            finally { mutable.value = mutable.value.copy(busy = null) }
        }
    }
}
