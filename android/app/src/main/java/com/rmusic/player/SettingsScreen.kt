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
import com.rmusic.player.data.GoogleAccountManager
import com.rmusic.player.data.AccountCloud
import com.rmusic.player.data.GoogleAccountProfile
import com.rmusic.player.data.googleSignInActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RMusicSettings(val dynamicColor: Boolean = true, val blur: Boolean = true, val highRefresh: Boolean = true,
    val automaticLyrics: Boolean = true, val wifiOnly: Boolean = false)
internal val LocalRMusicSettings = staticCompositionLocalOf { RMusicSettings() }
internal fun settingsPreferences(context: Context) = context.getSharedPreferences("rmusic_settings", Context.MODE_PRIVATE)
private fun readSettings(prefs: SharedPreferences) = RMusicSettings(prefs.getBoolean("dynamic_color", true), prefs.getBoolean("blur", true),
    prefs.getBoolean("high_refresh", true), prefs.getBoolean("automatic_lyrics", true), prefs.getBoolean("wifi_only", false))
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
@Composable internal fun SettingsScreen(library: LibraryViewModel, close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { settingsPreferences(context) }
    val settings = rememberRMusicSettings()
    val libraryState by library.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var downloads by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf(false) }
    var clearCache by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var accountBusy by remember { mutableStateOf(false) }
    var account by remember(context) { mutableStateOf(GoogleAccountManager.current(context)) }
    var accountMessage by remember { mutableStateOf("") }
    var deviceCode by remember { mutableStateOf("") }
    var linkDevice by remember { mutableStateOf(false) }
    val accountStatus by library.accountStatus.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    BackHandler { if (downloads) downloads = false else if (catalog) catalog = false else close() }
    if (downloads) { DownloadSettingsScreen { downloads = false }; return }
    if (catalog) { ExtensionCatalogScreen(close = { catalog = false }); return }
    fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    RMusicBackground {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item { SettingsHeader("Ajustes", close) }
            item {
                SettingsGroup {
                    SettingsSection("Cuenta")
                    if (account == null) {
                        SettingsLink(
                            Icons.Default.AccountCircle,
                            "Cuenta de Google",
                            if (GoogleAccountManager.configured) "Inicia sesión para vincular tu perfil de RMusic"
                            else "Falta el ID OAuth de Google en la configuración",
                            !accountBusy
                        ) {
                            val activity = context.googleSignInActivity()
                            if (activity == null) accountMessage = "No se pudo abrir el acceso de Google."
                            else if (!GoogleAccountManager.configured) {
                                accountMessage = "El acceso con Google no está disponible en esta versión."
                            } else scope.launch {
                                accountBusy = true
                                accountMessage = ""
                                try {
                                    GoogleAccountManager.signIn(activity)
                                        .onSuccess { account = it; accountMessage = "Cuenta de Google vinculada."; library.syncAccountLibrary() }
                                        .onFailure { accountMessage = GoogleAccountManager.errorMessage(it) }
                                } finally {
                                    accountBusy = false
                                }
                            }
                        }
                    } else {
                        GoogleAccountRow(account!!)
                        SettingsLink(Icons.Default.Sync, "Sincronizar playlists", accountStatus.ifBlank {
                            if (AccountCloud.connected(context)) "Recuperar y guardar playlists de esta cuenta" else "Vuelve a iniciar sesión para activar la nube"
                        }) { library.syncAccountLibrary() }
                        SettingsLink(Icons.Default.Devices, "Vincular PC o Roku", "Escribe el código que aparece en el otro dispositivo") {
                            deviceCode = ""; linkDevice = true
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                        SettingsLink(Icons.Default.Logout, "Cerrar sesión", account!!.email, !accountBusy) {
                            scope.launch {
                                accountBusy = true
                                accountMessage = ""
                                try {
                                    GoogleAccountManager.signOut(context)
                                    account = null
                                    accountMessage = "Sesión de Google cerrada."
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    account = GoogleAccountManager.current(context)
                                    accountMessage = "La cuenta local se cerró; Google Play no respondió."
                                } finally {
                                    accountBusy = false
                                }
                            }
                        }
                    }
                    if (accountBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp))
                    if (accountMessage.isNotBlank()) Text(accountMessage,
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.Extension, "Extensiones", "Catálogo y proveedores instalados") { catalog = true }
                }
            }
            item {
                SettingsGroup {
                    SettingsSection("Apariencia")
                    SettingsToggle(Icons.Default.Palette, "Color dinámico", "Colores de la portada y del sistema", settings.dynamicColor) { set("dynamic_color", it) }
                    SettingsToggle(Icons.Default.BlurOn, "Desenfoque", "Fondo ambiental del reproductor", settings.blur) { set("blur", it) }
                    SettingsToggle(Icons.Default.Speed, "Alta fluidez", "Solicitar 90 Hz o más durante la reproducción", settings.highRefresh) { set("high_refresh", it) }
                }
            }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.LibraryMusic, "Biblioteca local", if (libraryState.loading) "Buscando canciones…" else "${libraryState.songs.size} canciones · Toca para escanear", !libraryState.loading) {
                        library.refresh(); message = "Actualizando biblioteca local…"
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                    SettingsToggle(Icons.Default.Lyrics, "Letras automáticas", "Buscar versiones sincronizadas en LRCLIB", settings.automaticLyrics) {
                        set("automatic_lyrics", it); if (it) library.refresh()
                    }
                }
            }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.Download, "Descargas", "Red, proveedores, alternativas y búsqueda") { downloads = true }
                }
            }
            item {
                SettingsGroup {
                    SettingsLink(Icons.Default.Storage, "Caché de portadas", if (clearing) "Limpiando…" else "Borrar imágenes temporales", !clearing) { clearCache = true }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                    SettingsInfo(Icons.Default.Info, "RMusic para Android", "Motor de extensiones SpotiFLAC ${ExtensionRuntime.ENGINE_VERSION}")
                    SettingsLink(Icons.Default.Code, "Repositorio de RMusic", "Código Android y extensión Spotify + YouTube") { uriHandler.openUri("https://github.com/jemmdlher-boop/RMusic") }
                }
            }
            if (message.isNotBlank()) item { RMusicNotice(message) }
        }
    }
    if (clearCache) AlertDialog(onDismissRequest = { clearCache = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp), title = { Text("Limpiar caché de portadas") },
        text = { Text("Las portadas se cargarán de nuevo cuando se necesiten. Se conservan las canciones, letras y extensiones.") },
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
    if (linkDevice) AlertDialog(
        onDismissRequest = { if (!accountBusy) linkDevice = false },
        title = { Text("Vincular dispositivo") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Introduce el código mostrado en tu PC o Roku. Ese dispositivo tendrá acceso a las playlists de tu cuenta.")
            OutlinedTextField(deviceCode, { deviceCode = it.uppercase().filter { c -> c in "0123456789ABCDEF" }.take(10) }, label = { Text("Código de 10 caracteres") }, singleLine = true)
        } },
        confirmButton = { TextButton(enabled = !accountBusy && deviceCode.length == 10, onClick = {
            scope.launch {
                accountBusy = true
                try { val name = AccountCloud.approve(context, deviceCode); accountMessage = "$name vinculado a tu cuenta."; linkDevice = false }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { accountMessage = error.message ?: "No se pudo vincular el dispositivo."; linkDevice = false }
                finally { accountBusy = false }
            }
        }) { Text("Vincular") } },
        dismissButton = { TextButton(enabled = !accountBusy, onClick = { linkDevice = false }) { Text("Cancelar") } }
    )
}

@Composable private fun GoogleAccountRow(account: GoogleAccountProfile) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp)) {
        if (!account.photoUrl.isNullOrBlank()) AsyncImage(
            model = account.photoUrl,
            contentDescription = null,
            modifier = Modifier.size(44.dp).clip(CircleShape),
            contentScale = ContentScale.Crop
        ) else Icon(Icons.Default.AccountCircle, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(account.displayName.ifBlank { "Cuenta de Google" }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(account.email, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(.65f))
        }
        Icon(Icons.Default.Verified, "Cuenta vinculada", tint = MaterialTheme.colorScheme.primary)
    }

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
@Composable internal fun SettingsSection(text: String) { Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) }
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

@Composable private fun ExtensionCatalogScreen(close: () -> Unit, vm: ExtensionCatalogViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val settings = rememberRMusicSettings()
    var remove by remember { mutableStateOf<CatalogExtension?>(null) }
    var query by remember { mutableStateOf("") }
    var installedOnly by remember { mutableStateOf(false) }
    RMusicBackground {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { SettingsHeader("Extensiones", close) }
            item { Text("Extensión de RMusic", fontWeight = FontWeight.SemiBold) }
            item { Text("Spotify Web para búsquedas, álbumes, playlists y portadas. YouTube Music para reproducción y descargas. Se incluye en la aplicación; algunos servicios pueden requerir verificación.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(.65f)) }
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Buscar proveedor") }, singleLine = true)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    FilterChip(installedOnly, { installedOnly = !installedOnly }, label = { Text("Instaladas (${state.installed.size})") })
                    TextButton(vm::refresh, enabled = !state.loading && state.busy == null) { Text("Actualizar catálogo") }
                }
            }
            if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (state.message.isNotBlank()) item { RMusicNotice(state.message) }
            val visible = state.items.filter { it.name.contains(query, true) && (!installedOnly || it.id in state.installed) }
            if (!state.loading && visible.isEmpty()) item { Text("No hay extensiones para mostrar.") }
            items(visible, key = { it.id }) { item ->
                val installed = state.installed[item.id]
                SettingsGroup {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Default.Extension, null)
                            Column { Text(item.name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold); Text("Versión ${item.version}", fontSize = 12.sp) }
                        }
                        Text(item.description, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(.65f))
                        Text(if (item.compatible) "Motor SpotiFLAC · se verifica al instalar" else "Proveedor no reconocido por esta versión", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                        if (installed != null) {
                            Text("Paquete instalado: $installed", fontSize = 13.sp)
                            if (item.compatible) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Proveedor activo", Modifier.weight(1f))
                                Switch(item.id in state.enabled, { vm.enable(item, it) }, enabled = state.busy == null)
                            }
                        }
                        if (state.busy == item.id) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (installed == null || installed != item.version) Button({ vm.install(item) }, enabled = item.compatible && state.busy == null) {
                                Text(if (installed == null) "Instalar" else "Actualizar")
                            }
                            if (installed != null) OutlinedButton({ remove = item }, enabled = state.busy == null) { Text("Desinstalar") }
                        }
                    }
                }
            }
        }
    }
    remove?.let { item -> AlertDialog(onDismissRequest = { remove = null }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), shape = RoundedCornerShape(28.dp), title = { Text("Desinstalar ${item.name}") },
        text = { Text("Se eliminará el paquete y se desactivará el proveedor. Tus canciones descargadas se conservan.") },
        confirmButton = { TextButton({ vm.uninstall(item); remove = null }) { Text("Desinstalar") } }, dismissButton = { TextButton({ remove = null }) { Text("Cancelar") } }) }
}
