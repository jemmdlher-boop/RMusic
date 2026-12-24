package com.rmusic.player

import com.rmusic.player.engine.NetworkMonitor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import coil.compose.AsyncImage
import coil.request.ImageRequest

internal val LocalAmbientArtwork = staticCompositionLocalOf<Any?> { null }
internal object RMusicStyle {
    // Conserva la apariencia previa, con proporciones un poco más uniformes.
    val card = RoundedCornerShape(26.dp)
    val artwork = 18.dp
    val rowHeight = 82.dp
    val coverSize = 58.dp
    val glassBorder = BorderStroke(1.dp, Color.White.copy(alpha = .22f))
}

/** Shared, low-resolution atmospheric background; foreground content stays sharp. */
@Composable internal fun RMusicBackground(modifier: Modifier = Modifier, forceArtworkBlur: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val artwork = LocalAmbientArtwork.current
    // FullPlayer supplies its own larger cover layer. Rendering a second full
    // screen blur behind it was needlessly expensive on mid-range devices.
    val blurred = !forceArtworkBlur && LocalRMusicSettings.current.blur
    Box(Modifier.fillMaxSize().background(colors.background)) {
        if (blurred && artwork != null) {
            AsyncImage(
                model = rememberArtworkRequest(artwork, 112),
                contentDescription = null,
                modifier = Modifier.fillMaxSize().scale(1.12f).blur(28.dp),
                contentScale = ContentScale.Crop,
                alpha = if (android.os.Build.VERSION.SDK_INT >= 31) .28f else .08f
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color(0xFF172A56).copy(alpha = .55f),
            colors.primary.copy(alpha = .10f),
            Color.Transparent,
            colors.background.copy(alpha = .82f)
        ))))
        Box(modifier.fillMaxSize(), content = content)
    }
}

/**
 * Spotify serves every cover in several sizes behind the same image id. Songs keep the 640 px one
 * (for the player and the tags of downloads); lists and thumbnails ask for the 300 px one, about a
 * sixth of the bytes, so a playlist of 50 songs shows its covers at once even on mobile data.
 */
internal fun spotifyRendition(data: Any?, sizePx: Int): Any? {
    val url = when (data) { is String -> data; is android.net.Uri -> data.toString(); else -> return data }
    if (!url.startsWith("https://i.scdn.co/image/")) return data
    val small = sizePx <= 320
    val swapped = when {
        small -> url.replace("ab67616d0000b273", "ab67616d00001e02").replace("ab67616d000082c1", "ab67616d00001e02")
            .replace("ab6761610000e5eb", "ab67616100005174")
        else -> url.replace("ab67616d00001e02", "ab67616d0000b273")
    }
    return if (data is android.net.Uri) android.net.Uri.parse(swapped) else swapped
}

/**
 * Decode cover art close to the size at which it is drawn. Online artwork is
 * often several megapixels, and decoding it at source resolution makes list
 * scrolling stutter despite Coil's normal memory cache.
 */
@Composable internal fun rememberArtworkRequest(data: Any?, sizePx: Int): ImageRequest {
    val context = LocalContext.current
    // Reconnections counted when the image that failed was asked for; null while nothing failed.
    var failedAt by remember(data, sizePx) { mutableStateOf<Int?>(null) }
    var attempt by remember(data, sizePx) { mutableIntStateOf(0) }
    failedAt?.let { network ->
        // Coil gives up after one failure: once the connection is back, a new request asks again.
        LaunchedEffect(data, sizePx, network) {
            NetworkMonitor.restored.first { it != network }
            failedAt = null
            attempt++
        }
    }
    return remember(context, data, sizePx, attempt) {
        val online = data?.toString()?.startsWith("http") == true
        var network = 0
        ImageRequest.Builder(context)
            .data(spotifyRendition(data, sizePx))
            .size(sizePx)
            .crossfade(false)
            // Makes the new request differ from the failed one, without changing its place in the cache.
            .apply { if (attempt > 0) setParameter("rmusic_retry", attempt, memoryCacheKey = null) }
            .listener(onStart = { network = NetworkMonitor.restored.value }, onError = { _, result ->
                if (online) {
                    failedAt = network
                    if (com.rmusic.player.playback.OnlinePlaybackRecovery.isConnectionFailure(result.throwable)) NetworkMonitor.unanswered()
                }
            })
            .build()
    }
}

@Composable internal fun RMusicNotice(text: String) {
    Surface(Modifier.fillMaxWidth(), shape = RMusicStyle.card, color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(.14f))) {
        Text(text, Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Respeta "Quitar animaciones" del sistema: con escala 0 la interfaz aparece sin transición. */
@Composable internal fun rememberMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        android.provider.Settings.Global.getFloat(context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
}

/** Entrada escalonada de la primera pantalla: cada elemento sube y aparece con un ligero retraso. */
@Composable internal fun Modifier.staggeredEntrance(index: Int): Modifier {
    val motion = rememberMotionEnabled()
    var shown by remember { mutableStateOf(!motion || index >= 12) }
    LaunchedEffect(Unit) {
        if (!shown) { delay(index.coerceAtMost(8) * 45L); shown = true }
    }
    val progress by animateFloatAsState(if (shown) 1f else 0f, tween(460, easing = FastOutSlowInEasing), label = "entrada")
    return graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * 18.dp.toPx()
    }
}

/** Respuesta al tacto: el elemento se reduce mientras el dedo está apoyado y vuelve con un rebote suave. */
@Composable internal fun Modifier.pressScale(): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) .96f else 1f, spring(dampingRatio = .6f, stiffness = 700f), label = "pulsación")
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .pointerInput(Unit) {
            detectTapGestures(onPress = {
                pressed = true
                try { tryAwaitRelease() } finally { pressed = false }
            })
        }
}

/** Marcador de carga con pulso suave; sustituye a la pantalla vacía mientras llegan los datos. */
@Composable internal fun SkeletonBlock(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "esqueleto")
    val alpha by transition.animateFloat(
        initialValue = .10f, targetValue = .24f,
        animationSpec = infiniteRepeatable(tween(950, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulso"
    )
    Box(modifier.clip(RMusicStyle.card).background(Color.White.copy(alpha = alpha)))
}
