package com.rmusic.player

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.imageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RMusicSettings(val dynamicColor: Boolean = true, val blur: Boolean = true, val highRefresh: Boolean = true,
    val automaticLyrics: Boolean = true, val wifiOnly: Boolean = false, val videoBackground: Boolean = true,
    val stopOnClose: Boolean = true, val adaptiveBars: Boolean = true)
internal val LocalRMusicSettings = staticCompositionLocalOf { RMusicSettings() }
internal fun settingsPreferences(context: Context) = context.getSharedPreferences("rmusic_settings", Context.MODE_PRIVATE)
private fun readSettings(prefs: SharedPreferences) = RMusicSettings(prefs.getBoolean("dynamic_color", true), prefs.getBoolean("blur", true),
    prefs.getBoolean("high_refresh", true), prefs.getBoolean("automatic_lyrics", true), prefs.getBoolean("wifi_only", false),
    prefs.getBoolean("video_background", true), prefs.getBoolean("stop_on_close", true),
    prefs.getBoolean("adaptive_bars", true))
@Composable internal fun rememberRMusicSettings(): RMusicSettings {
    val context = LocalContext.current
    val prefs = remember(context) { settingsPreferences(context) }
    var settings by remember(prefs) { mutableStateOf(readSettings(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> settings = readSettings(prefs) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
@Composable internal fun SettingsScreen(library: LibraryViewModel, tasteChanged: () -> Unit = {}, close: () -> Unit) {
    var pickingArtists by remember { mutableStateOf(false) }
    if (pickingArtists) {
        ArtistPickerScreen(firstTime = false) { changed -> pickingArtists = false; if (changed) tasteChanged() }
        return
    }
    val context = LocalContext.current
    val prefs = remember(context) { settingsPreferences(context) }
    val settings = rememberRMusicSettings()
    val libraryState by library.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var downloads by remember { mutableStateOf(false) }
    var clearCache by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    BackHandler { if (downloads) downloads = false else close() }
    fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    // 0 = Ajustes, 1 = Descargas: the downloads page slides over the settings.
    val page = if (downloads) 1 else 0
    androidx.compose.animation.AnimatedContent(page, transitionSpec = { Motion.push(targetState > initialState) }, label = "página de ajustes") { current ->
    when (current) {
    1 -> DownloadSettingsScreen { downloads = false }
    else -> RMusicBackground {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { SettingsHeader("Ajustes", close) }
            item { SettingsSection("Apariencia") }
            item {
                SettingsGroup {
                    SettingsToggle(Icons.Default.Palette, "Color dinámico", "Colores de la portada y del sistema", settings.dynamicColor) { set("dynamic_color", it) }
                    SettingsToggle(Icons.Default.BlurOn, "Desenfoque", "Fondo ambiental del reproductor", settings.blur) { set("blur", it) }
                    SettingsToggle(Icons.Default.UnfoldLess, "Barra y reproductor adaptativos", "Se hacen pequeños mientras solo escuchas y vuelven al tocar la pantalla", settings.adaptiveBars) { set("adaptive_bars", it) }
                    SettingsToggle(Icons.Default.Videocam, "Videoclip de fondo", "El videoclip llena la pantalla del reproductor cuando la canción tiene uno. También se cambia con el botón junto al título. Usa datos", settings.videoBackground) { set("video_background", it) }
                    SettingsToggle(Icons.Default.Speed, "Alta fluidez", "Solicitar 90 Hz o más durante la reproducción", settings.highRefresh) { set("high_refresh", it) }
                }
            }
            item { SettingsSection("Reproducción") }
            item {
                SettingsGroup {
                    SettingsToggle(Icons.Default.PowerSettingsNew, "Detener al cerrar la app", "Al quitar RMusic de las apps recientes, la música se detiene hasta que la vuelvas a abrir", settings.stopOnClose) { set("stop_on_close", it) }
                }
            }
            item { SettingsSection("Biblioteca y letras") }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.LibraryMusic, "Escanear biblioteca", if (libraryState.loading) "Buscando canciones…" else "${libraryState.songs.size} canciones en este teléfono", !libraryState.loading) {
                        library.refresh(); message = "Actualizando biblioteca local…"
                    }
                    SettingsToggle(Icons.Default.Lyrics, "Letras automáticas", "Buscar versiones sincronizadas en LRCLIB", settings.automaticLyrics) {
                        set("automatic_lyrics", it); if (it) library.refresh()
                    }
                }
            }
            item { SettingsSection("Música en línea") }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.Favorite, "Tus artistas favoritos", "Cambia los artistas con los que RMusic arma tu Inicio") { pickingArtists = true }
                    SettingsLink(Icons.Default.Download, "Descargas", "Red, búsqueda y región") { downloads = true }
                    SettingsInfo(Icons.Default.Cloud, "Catálogo y audio", "Spotify para buscar y explorar · YouTube Music para escuchar y descargar")
                }
            }
            item { SettingsSection("Almacenamiento") }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.Storage, "Caché de portadas", if (clearing) "Limpiando…" else "Borrar imágenes temporales", !clearing) { clearCache = true }
                    SettingsInfo(Icons.Default.Folder, "Carpeta de música", "Música / RMusic")
                }
            }
            item { SettingsSection("Acerca de") }
            item {
                SettingsGroup {
                    SettingsInfo(Icons.Default.Info, "RMusic ${BuildConfig.VERSION_NAME}", "Motor de música ${com.rmusic.player.engine.MusicEngine.VERSION}")
                    SettingsLink(Icons.Default.Code, "Código fuente", "Repositorio de RMusic en GitHub") { uriHandler.openUri("https://github.com/jemmdlher-boop/RMusic") }
                }
            }
            if (message.isNotBlank()) item { RMusicNotice(message) }
        }
    }
    }
    }
    if (clearCache) AlertDialog(onDismissRequest = { clearCache = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp), title = { Text("Limpiar caché de portadas") },
        text = { Text("Las portadas se cargarán de nuevo cuando se necesiten. Se conservan las canciones y las letras.") },
        confirmButton = { TextButton(onClick = {
            clearCache = false; clearing = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { context.imageLoader.memoryCache?.clear(); context.imageLoader.diskCache?.clear() }
                    message = "Caché de portadas eliminada."
                } catch (_: Exception) { message = "No se pudo limpiar la caché." }
                finally { clearing = false }
            }
        }) { Text("Limpiar") } }, dismissButton = { TextButton({ clearCache = false }) { Text("Cancelar") } })
}

@Composable internal fun SettingsHeader(title: String, back: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
        Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold)
    }
}
@Composable internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RMusicStyle.card,
        color = MaterialTheme.colorScheme.surface,
        border = RMusicStyle.glassBorder) { Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), content = content) }
}
@Composable internal fun SettingsSection(text: String) { Text(text.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) }
@Composable internal fun SettingsInfo(icon: ImageVector, title: String, detail: String) { SettingsRow(icon, title, detail) {} }
@Composable internal fun SettingsLink(icon: ImageVector, title: String, detail: String, enabled: Boolean = true, action: () -> Unit) {
    SettingsRow(icon, title, detail, Modifier.clickable(enabled = enabled, onClick = action)) { Icon(Icons.Default.ChevronRight, null) }
}
@Composable internal fun SettingsToggle(icon: ImageVector, title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    SettingsRow(icon, title, detail) { Switch(checked, change) }
}
@Composable private fun SettingsRow(icon: ImageVector, title: String, detail: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
        Icon(icon, null, Modifier.size(25.dp), tint = MaterialTheme.colorScheme.onSurface.copy(.75f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, fontSize = 18.sp)
            Text(detail, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(.65f))
        }
        trailing()
    }
}
