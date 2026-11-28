package com.rmusic.player.update

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

private val Cyan = Color(0xFF19D9FF)
private val Coral = Color(0xFFFF5A3C)
private val Magenta = Color(0xFFFF2BD6)
private val Ink = Color(0xFF0B0814)

private sealed interface Step {
    data object Announce : Step
    data class Login(val error: String? = null) : Step
    data class Downloading(val progress: Float) : Step
    data class NeedPermission(val apk: File) : Step
    data object Installing : Step
    data class Failed(val message: String) : Step
}

/**
 * Checks once per cold start for a newer RMusic and, if there is one, shows the update dialog over
 * the app. Does nothing when the build has no update server or the app came from Google Play.
 */
@Composable
fun UpdateGate(enabled: Boolean) {
    val context = LocalContext.current
    var release by remember { mutableStateOf<AppRelease?>(null) }
    LaunchedEffect(enabled) { if (enabled) release = UpdateClient.checkForUpdate(context.applicationContext) }
    release?.let { UpdateDialog(it) { release = null } }
}

@Composable
private fun UpdateDialog(release: AppRelease, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(Step.Announce) }
    var job by remember { mutableStateOf<Job?>(null) }
    val installStatus by UpdateClient.installStatus.collectAsState()

    fun install(apk: File) {
        if (!UpdateClient.canInstall(context)) { step = Step.NeedPermission(apk); return }
        step = Step.Installing
        job = scope.launch {
            runCatching { UpdateClient.install(context, apk) }.onFailure { step = Step.Failed(it.message ?: "No se pudo instalar.") }
        }
    }
    fun start() {
        if (!UpdateClient.hasToken(context)) { step = Step.Login(); return }
        step = Step.Downloading(0f)
        job = scope.launch {
            runCatching { UpdateClient.download(context, release) { step = Step.Downloading(it) } }
                .onSuccess(::install)
                .onFailure { error ->
                    if (error is kotlinx.coroutines.CancellationException) return@onFailure
                    step = if (error is UpdateException && error.needsLogin) Step.Login(error.message) else Step.Failed(error.message ?: "Error desconocido.")
                }
        }
    }
    LaunchedEffect(installStatus) {
        val status = installStatus ?: return@LaunchedEffect
        if (status.startsWith("error:") && step is Step.Installing) step = Step.Failed(status.removePrefix("error:"))
    }
    // Coming back from the "Instalar apps desconocidas" screen re-checks the permission.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, step) {
        val observer = LifecycleEventObserver { _, event ->
            val waiting = step as? Step.NeedPermission
            if (event == Lifecycle.Event.ON_RESUME && waiting != null && UpdateClient.canInstall(context)) install(waiting.apk)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val busy = step is Step.Downloading || step is Step.Installing
    Dialog(onDismissRequest = { if (!busy) { UpdateClient.snooze(context, release); onClose() } },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(20.dp).widthIn(max = 460.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Ink,
            border = BorderStroke(1.dp, Brush.linearGradient(listOf(Cyan.copy(.6f), Magenta.copy(.5f), Coral.copy(.6f))))) {
            Column(Modifier.background(Brush.verticalGradient(listOf(Color(0xFF2A1240).copy(.55f), Color.Transparent))).padding(24.dp)) {
                Text("ACTUALIZACIÓN", color = Cyan, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("RMusic ${release.versionName}", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(buildString {
                    if (release.sizeBytes > 0) append("%.1f MB".format(release.sizeBytes / 1_048_576.0))
                    if (release.publishedAt.length >= 10) { if (isNotEmpty()) append(" · "); append(release.publishedAt.take(10)) }
                }, color = Color.White.copy(.6f), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                AnimatedContent(step, transitionSpec = { fadeIn() togetherWith fadeOut() },
                    contentKey = { it::class }, label = "update-step") { current ->
                    when (current) {
                        Step.Announce -> Column {
                            Text("Novedades", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Text(release.notes.ifBlank { "Mejoras y correcciones." }, color = Color.White.copy(.78f),
                                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
                            Actions(primary = "Actualizar", onPrimary = ::start, secondary = "Recordar más tarde") {
                                UpdateClient.snooze(context, release); onClose()
                            }
                        }
                        is Step.Login -> LoginForm(current.error, onCancel = { step = Step.Announce }) { email, password, done ->
                            scope.launch {
                                runCatching { UpdateClient.signIn(context, email, password) }
                                    .onSuccess { start() }
                                    .onFailure { step = Step.Login(it.message ?: "No se pudo iniciar sesión.") }
                                done()
                            }
                        }
                        is Step.Downloading -> Column {
                            Text(if (current.progress >= 0) "Descargando… ${(current.progress * 100).toInt()} %" else "Descargando…", color = Color.White)
                            Spacer(Modifier.height(12.dp))
                            if (current.progress >= 0) LinearProgressIndicator(progress = { current.progress }, Modifier.fillMaxWidth()
                                .semantics { contentDescription = "Progreso de la descarga" }, color = Cyan, trackColor = Color.White.copy(.12f))
                            else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Cyan, trackColor = Color.White.copy(.12f))
                            Spacer(Modifier.height(8.dp))
                            Text("Al terminar se comprobarán la huella SHA-256 y la firma.", color = Color.White.copy(.55f), style = MaterialTheme.typography.bodySmall)
                            Actions(primary = null, onPrimary = {}, secondary = "Cancelar") { job?.cancel(); step = Step.Announce }
                        }
                        is Step.NeedPermission -> Column {
                            Text("Permiso necesario", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Text("La actualización está verificada. Para instalarla, Android pide que permitas a RMusic " +
                                "«Instalar apps desconocidas». Activa el interruptor en la pantalla que se abrirá y vuelve: " +
                                "la instalación seguirá sola. Puedes desactivarlo después.",
                                color = Color.White.copy(.78f), style = MaterialTheme.typography.bodyMedium)
                            Actions(primary = "Abrir ajustes", onPrimary = {
                                runCatching { context.startActivity(UpdateClient.unknownSourcesSettings(context)) }
                            }, secondary = "Ahora no") { UpdateClient.snooze(context, release); onClose() }
                        }
                        Step.Installing -> Column {
                            Text("Abriendo el instalador de Android…", color = Color.White)
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Magenta, trackColor = Color.White.copy(.12f))
                            Spacer(Modifier.height(8.dp))
                            Text("Confirma la instalación en la ventana del sistema. RMusic se reiniciará con la nueva versión.",
                                color = Color.White.copy(.6f), style = MaterialTheme.typography.bodySmall)
                            Actions(primary = null, onPrimary = {}, secondary = "Cerrar") { onClose() }
                        }
                        is Step.Failed -> Column {
                            Text("No se pudo actualizar", color = Coral, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Text(current.message, color = Color.White.copy(.8f), style = MaterialTheme.typography.bodyMedium)
                            Actions(primary = "Reintentar", onPrimary = ::start, secondary = "Recordar más tarde") {
                                UpdateClient.snooze(context, release); onClose()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Actions(primary: String?, onPrimary: () -> Unit, secondary: String, onSecondary: () -> Unit) {
    Spacer(Modifier.height(20.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onSecondary) { Text(secondary, color = Color.White.copy(.75f)) }
        if (primary != null) {
            Spacer(Modifier.width(8.dp))
            Button(onPrimary, colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Color.Black)) {
                Text(primary, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LoginForm(error: String?, onCancel: () -> Unit, onSubmit: (String, String, () -> Unit) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White,
        focusedBorderColor = Cyan, unfocusedBorderColor = Color.White.copy(.25f), focusedLabelColor = Cyan,
        unfocusedLabelColor = Color.White.copy(.6f), cursorColor = Cyan)
    Column {
        Text("Las descargas son solo para cuentas autorizadas. Inicia sesión una vez; RMusic guarda un acceso " +
            "revocable para este teléfono, no tu contraseña.", color = Color.White.copy(.75f), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Correo") }, singleLine = true, colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Contraseña") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
        if (error != null) { Spacer(Modifier.height(8.dp)); Text(error, color = Coral, style = MaterialTheme.typography.bodySmall) }
        Actions(primary = if (sending) "Entrando…" else "Entrar", onPrimary = {
            if (!sending && email.isNotBlank() && password.isNotEmpty()) { sending = true; onSubmit(email, password) { sending = false } }
        }, secondary = "Volver", onSecondary = onCancel)
    }
}
