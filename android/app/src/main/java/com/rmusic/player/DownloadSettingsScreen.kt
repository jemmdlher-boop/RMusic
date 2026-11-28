package com.rmusic.player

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
import androidx.compose.ui.unit.sp

@Composable internal fun DownloadSettingsScreen(close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { settingsPreferences(context) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // Observe preference changes even when a switch leaves the provider list unchanged.
    val currentRevision = revision
    fun flag(key: String, default: Boolean = false) = prefs.getBoolean(key, default)
    fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    val tab = remember(currentRevision) { prefs.getString("search_tab", "all").orEmpty() }
    BackHandler { close() }
    RMusicBackground {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item { SettingsHeader("Descargas", close) }
            item { SettingsSection("Red") }
            item { SettingsGroup {
                SettingsToggle(Icons.Default.Wifi, "Solo por Wi-Fi", "Se aplica a las nuevas descargas", flag("wifi_only")) { set("wifi_only", it) }
                SettingsToggle(Icons.Default.Download, "Servicio de descarga nativo", "Mantener las descargas activas con una notificación. Desactivado: Android administra su ejecución.", flag("native_download_service", true)) { set("native_download_service", it) }
            } }
            item { SettingsSection("Búsqueda") }
            item { SettingsGroup {
                Text("Pestaña predeterminada", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), fontSize = 16.sp)
                Column(Modifier.padding(horizontal = 20.dp)) {
                    listOf("all" to "Todo", "track" to "Canciones", "artist" to "Artistas", "album" to "Álbumes", "playlist" to "Listas de reproducción").chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (id, label) -> FilterChip(tab == id, { prefs.edit().putString("search_tab", id).apply() }, label = { Text(label) }, modifier = Modifier.weight(1f)) }
                        }
                    }
                    Text("Se aplica al iniciar una búsqueda.", style = MaterialTheme.typography.bodySmall)
                }
            } }
            item { SettingsSection("Archivos") }
            item { SettingsGroup {
                SettingsToggle(Icons.Default.SaveAlt, "Exportar descargas fallidas", "Guardar un TXT por canción fallida en Descargas / RMusic", flag("export_failed_downloads")) { set("export_failed_downloads", it) }
            } }
        }
    }
}
