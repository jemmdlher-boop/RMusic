package com.rmusic.player

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import gobackend.Gobackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun applyDownloadNetworkSettings(context: Context) {
    val prefs = settingsPreferences(context)
    Gobackend.setNetworkCompatibilityOptions(prefs.getBoolean("network_compatibility", false), false)
    Gobackend.setSongLinkNetworkOptions(prefs.getBoolean("network_compatibility", false), false)
    Gobackend.setAllowPrivateNetwork(prefs.getBoolean("allow_private_network", false))
    val installed = JSONArray(Gobackend.getInstalledExtensions())
    val downloaders = (0 until installed.length()).map { installed.getJSONObject(it) }
        .filter { it.optBoolean("enabled") && it.optBoolean("has_download_provider") && it.optString("status") != "error" }
        .map { it.getString("id") }
    // The Go fallback loop needs an explicit provider list to try alternatives.
    val priority = downloaders.sortedBy { when (it) {
        ExtensionRuntime.DEFAULT_PROVIDER -> 0
        else -> 1
    } }
    Gobackend.setProviderPriorityJSON(JSONArray(priority).toString())
    val backup = prefs.getStringSet("backup_extensions", null)
    Gobackend.setExtensionFallbackProviderIDsJSON(if (backup == null) "null" else JSONArray(backup.toList()).toString())
}

@Composable internal fun DownloadSettingsScreen(close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { settingsPreferences(context) }
    var revision by remember { mutableIntStateOf(0) }
    var providers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var showBackups by remember { mutableStateOf(false) }
    var showRegion by remember { mutableStateOf(false) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(revision) {
        try {
            providers = withContext(Dispatchers.IO) {
                val installed = ExtensionRuntime.installed(context).filter { it.optBoolean("enabled") }
                applyDownloadNetworkSettings(context)
                installed
            }
            error = ""
        } catch (_: Exception) { error = "No se pudieron aplicar los ajustes de extensiones. Vuelve a abrir esta pantalla para reintentar." }
    }
    // Observe preference changes even when a switch leaves the provider list unchanged.
    val currentRevision = revision
    fun flag(key: String, default: Boolean = false) = prefs.getBoolean(key, default)
    fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    val primary = remember(currentRevision) { prefs.getString("search_provider", "").orEmpty() }
    val tab = remember(currentRevision) { prefs.getString("search_tab", "all").orEmpty() }
    val region = remember(currentRevision) { prefs.getString("songlink_region", "US").orEmpty() }
    val downloaders = providers.filter { it.optBoolean("has_download_provider") }
    val backups = remember(currentRevision, downloaders) {
        prefs.getStringSet("backup_extensions", null)?.toSet() ?: downloaders.map { it.getString("id") }.toSet()
    }
    BackHandler { if (showBackups) showBackups = false else if (showRegion) showRegion = false else close() }
    RMusicBackground {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item { SettingsHeader("Descargas", close) }
            item { SettingsSection("Red y segundo plano") }
            item { SettingsGroup {
                SettingsToggle(Icons.Default.Wifi, "Solo por Wi-Fi", "Se aplica a las nuevas descargas", flag("wifi_only")) { set("wifi_only", it) }
                SettingsToggle(Icons.Default.Download, "Servicio de descarga nativo", "Mantener las descargas activas con una notificación. Desactivado: Android administra su ejecución.", flag("native_download_service", true)) { set("native_download_service", it) }
                SettingsToggle(Icons.Default.Shield, "Compatibilidad de red", "Permitir conexiones HTTP de los proveedores; los certificados HTTPS siguen verificándose", flag("network_compatibility")) { set("network_compatibility", it) }
                SettingsToggle(Icons.Default.Dns, "Permitir red local", "Permitir a las extensiones acceder a direcciones locales y privadas", flag("allow_private_network")) { set("allow_private_network", it) }
            } }
            item { SettingsSection("Buscar fuente") }
            item { SettingsGroup {
                SettingsSection("Proveedor principal")
                Column(Modifier.padding(horizontal = 22.dp)) {
                    FilterChip(primary.isEmpty(), { prefs.edit().putString("search_provider", "").apply() }, label = { Text("Automático") })
                    providers.filter { it.optBoolean("has_metadata_provider") }.forEach { provider ->
                        FilterChip(primary == provider.optString("id"), { prefs.edit().putString("search_provider", provider.getString("id")).apply() }, label = { Text(provider.optString("display_name")) })
                    }
                    if (providers.isEmpty()) Text("Instala y activa un proveedor en Extensiones.")
                }
                SettingsSection("Pestaña de búsqueda predeterminada")
                Column(Modifier.padding(horizontal = 22.dp)) {
                    listOf("all" to "Todo", "track" to "Canciones", "artist" to "Artistas", "album" to "Álbumes", "playlist" to "Listas de reproducción").chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (id, label) -> FilterChip(tab == id, { prefs.edit().putString("search_tab", id).apply() }, label = { Text(label) }, modifier = Modifier.weight(1f)) }
                        }
                    }
                    Text("Se aplica al iniciar una búsqueda. Si el proveedor no ofrece esa categoría, se muestra Todo.", style = MaterialTheme.typography.bodySmall)
                }
                SettingsToggle(Icons.Default.Sync, "Cambio automático", "Probar extensiones alternativas si una descarga falla", flag("download_fallback", true)) { set("download_fallback", it) }
                SettingsLink(Icons.Default.Extension, "Respaldo de extensiones", "${downloaders.count { it.optString("id") in backups }} proveedores alternativos seleccionados") { showBackups = true }
            } }
            item { SettingsSection("Descargar") }
            item { SettingsGroup {
                SettingsLink(Icons.Default.Public, "Región de SongLink", region) { showRegion = true }
                SettingsToggle(Icons.Default.SaveAlt, "Exportar descargas fallidas", "Guardar un TXT por canción fallida en Descargas / RMusic", flag("export_failed_downloads")) { set("export_failed_downloads", it) }
                SettingsInfo(Icons.Default.AudioFile, "Calidad", "Elige la calidad al descargar una canción o un álbum")
                SettingsInfo(Icons.Default.Folder, "Archivos de música", "Música / RMusic")
            } }
            if (error.isNotEmpty()) item { RMusicNotice(error) }
        }
    }
    if (showBackups) AlertDialog(onDismissRequest = { showBackups = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp), title = { Text("Extensiones alternativas") }, text = {
        Column {
            if (downloaders.isEmpty()) Text("No hay extensiones de descarga activas.")
            downloaders.forEach { provider ->
                val id = provider.getString("id")
                Row {
                    Checkbox(id in backups, { checked -> prefs.edit().putStringSet("backup_extensions", if (checked) backups + id else backups - id).apply() })
                    Text(provider.optString("display_name"), Modifier.padding(top = 12.dp).weight(1f))
                }
            }
            TextButton({ prefs.edit().remove("backup_extensions").apply() }) { Text("Todas, incluidas las nuevas") }
        }
    }, confirmButton = { TextButton({ showBackups = false }) { Text("Listo") } })
    if (showRegion) {
        var draft by remember { mutableStateOf(region) }
        val valid = draft.uppercase(java.util.Locale.ROOT) in java.util.Locale.getISOCountries().toSet()
        AlertDialog(onDismissRequest = { showRegion = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp), title = { Text("Región de SongLink") }, text = {
            Column {
                Text("Código de país de dos letras: MX, US, ES, AR, CO…")
                OutlinedTextField(draft, { draft = it.filter(Char::isLetter).take(2).uppercase(java.util.Locale.ROOT) }, label = { Text("País") }, singleLine = true, isError = !valid)
            }
        }, confirmButton = { TextButton({ prefs.edit().putString("songlink_region", draft).apply(); showRegion = false }, enabled = valid) { Text("Guardar") } }, dismissButton = { TextButton({ showRegion = false }) { Text("Cancelar") } })
    }
}
