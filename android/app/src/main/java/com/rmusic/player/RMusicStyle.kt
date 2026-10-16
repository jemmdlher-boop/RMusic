package com.rmusic.player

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
 * Decode cover art close to the size at which it is drawn. Online artwork is
 * often several megapixels, and decoding it at source resolution makes list
 * scrolling stutter despite Coil's normal memory cache.
 */
@Composable internal fun rememberArtworkRequest(data: Any?, sizePx: Int): ImageRequest {
    val context = LocalContext.current
    return remember(context, data, sizePx) {
        ImageRequest.Builder(context)
            .data(data)
            .size(sizePx)
            .crossfade(false)
            .build()
    }
}

@Composable internal fun RMusicNotice(text: String) {
    Surface(Modifier.fillMaxWidth(), shape = RMusicStyle.card, color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(.14f))) {
        Text(text, Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}
