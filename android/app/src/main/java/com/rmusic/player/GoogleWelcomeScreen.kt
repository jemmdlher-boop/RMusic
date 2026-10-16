package com.rmusic.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rmusic.player.data.GoogleAccountManager
import com.rmusic.player.data.googleSignInActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Shown before the library/ViewModels and media permission request are started. */
@Composable internal fun GoogleWelcomeScreen(onContinue: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf<Job?>(null) }
    var message by rememberSaveable { mutableStateOf("") }
    val currentContinue by rememberUpdatedState(onContinue)

    BackHandler(enabled = busy) { attempt?.cancel() }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF96AEFF), onPrimary = Color(0xFF08112B),
        background = Color(0xFF080C18), surface = Color(0xFF17213A),
        onSurface = Color.White, onBackground = Color.White,
        onSurfaceVariant = Color(0xFFC2C8DA)
    )) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color(0xFF182747), Color(0xFF080C18), Color(0xFF101A30)
        )))) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp)) {
                Column(
                    Modifier.align(Alignment.Center).widthIn(max = 440.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    Surface(shape = RoundedCornerShape(30.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .24f))) {
                        Icon(Icons.Default.LibraryMusic, null, Modifier.padding(25.dp).size(58.dp),
                            tint = MaterialTheme.colorScheme.primary)
                    }
                    Text("Bienvenido a RMusic", fontSize = 32.sp, lineHeight = 38.sp,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text("Tu música, a tu manera.", fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Text("Inicia sesión con Google para personalizar tu perfil.",
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            val activity = context.googleSignInActivity()
                            if (activity == null) {
                                message = "No se pudo abrir el acceso de Google. Vuelve a abrir RMusic."
                            } else {
                                busy = true
                                message = ""
                                attempt = scope.launch {
                                    try {
                                        GoogleAccountManager.signIn(activity)
                                            .onSuccess { currentContinue() }
                                            .onFailure { message = GoogleAccountManager.errorMessage(it) }
                                    } finally {
                                        busy = false
                                        attempt = null
                                    }
                                }
                            }
                        },
                        enabled = !busy && GoogleAccountManager.configured,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1F1F1F))
                    ) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text("Conectando…")
                        } else Text("Continuar con Google", fontWeight = FontWeight.Medium, fontSize = 16.sp)
                    }
                    if (!GoogleAccountManager.configured) Text("El acceso con Google no está disponible en esta versión.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    if (message.isNotBlank()) Text(message,
                        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    TextButton(onClick = {
                        GoogleAccountManager.completeWelcome(context)
                        currentContinue()
                    }, enabled = !busy) { Text("Ahora no") }
                    Text("Puedes gestionar tu cuenta desde Ajustes cuando quieras.",
                        fontSize = 13.sp, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .8f))
                }
            }
        }
    }
}
