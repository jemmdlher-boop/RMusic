package com.rmusic.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// Colours of the app icon: cyan, coral and magenta.
private val Cyan = Color(0xFF19D9FF)
private val Coral = Color(0xFFFF5A3C)
private val Magenta = Color(0xFFFF2BD6)

// The icon's "R", in the 108-unit space of the adaptive icon (see ic_launcher_foreground.xml).
private const val R_PATH = "M43,38 L43,70 L49.5,70 L49.5,57 L54,57 L60.5,70 L68,70 L60.6,55.6 C64.8,54 67,50.6 67,46.8 " +
    "C67,41.4 62.8,38 56.6,38 Z M49.5,43.6 L56.2,43.6 C59,43.6 60.5,44.9 60.5,47.4 C60.5,49.9 59,51.4 56.2,51.4 L49.5,51.4 Z"
// The progress ring runs from 12 o'clock clockwise for 300°, ending at the playhead dot.
private const val RING_SWEEP = 300f

/**
 * Opening animation with the app icon, drawn live, once per cold start over the app loading below:
 * the progress ring traces itself with the playhead dot at its tip, the "R" springs in, the halo
 * breathes and the name rises; then the icon opens outward and fades to reveal the first screen.
 */
@Composable
internal fun IntroSplash(onFinished: () -> Unit) {
    val motion = rememberMotionEnabled()
    val ring = remember { Animatable(0f) }      // ring traced, 0..1
    val letter = remember { Animatable(0f) }    // "R" arrival (spring, may overshoot)
    val glow = remember { Animatable(0f) }      // halo behind the icon
    val title = remember { Animatable(0f) }     // name and tagline
    val exit = remember { Animatable(0f) }      // final opening, 0..1
    val pulse by rememberInfiniteTransition(label = "pulso del punto").animateFloat(0f, 1f,
        infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "pulso")
    val letterPath = remember {
        PathParser().parsePathString(R_PATH).toPath().apply { fillType = PathFillType.EvenOdd }
    }

    LaunchedEffect(Unit) {
        if (!motion) {
            // Reduced motion: the finished icon, a short still pause and a fade.
            ring.snapTo(1f); letter.snapTo(1f); glow.snapTo(.6f); title.snapTo(1f)
            delay(500)
            exit.animateTo(1f, tween(250))
            onFinished()
            return@LaunchedEffect
        }
        listOf(
            async { delay(120); ring.animateTo(1f, tween(1_150, easing = FastOutSlowInEasing)) },
            async { delay(300); glow.animateTo(1f, tween(700)); glow.animateTo(.6f, tween(600)) },
            async { delay(720); letter.animateTo(1f, spring(dampingRatio = .52f, stiffness = 260f)) },
            async { delay(1_000); title.animateTo(1f, tween(600, easing = FastOutSlowInEasing)) }
        ).awaitAll()
        delay(300)
        exit.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
        onFinished()
    }

    val e = exit.value
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = 1f - e }.background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        // The icon's violet glow, filling the screen softly.
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(
                listOf(Color(0xFF22123A).copy(alpha = .9f * glow.value), Color(0xFF0B0814).copy(alpha = .6f), Color.Black),
                center = Offset(size.width / 2, size.height * .44f), radius = size.maxDimension * .6f))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.size(220.dp).graphicsLayer {
                val grow = 1f + e * .55f
                scaleX = grow; scaleY = grow
            }) {
                // 72 icon units (18..90) fill the canvas.
                val u = size.minDimension / 72f
                fun p(x: Float, y: Float) = Offset((x - 18f) * u, (y - 18f) * u)
                val center = p(54f, 54f)
                val radius = 27f * u
                val arcTopLeft = Offset(center.x - radius, center.y - radius)
                val arcSize = Size(radius * 2, radius * 2)
                val gradient = Brush.linearGradient(listOf(Cyan, Coral, Magenta), start = p(80f, 24f), end = p(28f, 84f))
                val r = ring.value
                val sweep = RING_SWEEP * r

                // Halo
                drawCircle(Brush.radialGradient(
                    listOf(Magenta.copy(alpha = .30f * glow.value), Cyan.copy(alpha = .18f * glow.value), Color.Transparent),
                    center = center, radius = radius * 2.1f), radius = radius * 2.1f, center = center)
                // Track, glow and progress
                drawCircle(Color.White.copy(alpha = .12f * r.coerceAtMost(1f)), radius, center, style = Stroke(5.5f * u))
                if (sweep > 0f) {
                    drawArc(gradient, -90f, sweep, false, arcTopLeft, arcSize, alpha = .18f,
                        style = Stroke(11f * u, cap = StrokeCap.Round))
                    drawArc(gradient, -90f, sweep, false, arcTopLeft, arcSize,
                        style = Stroke(5.5f * u, cap = StrokeCap.Round))
                    // Playhead at the tip of the ring, pulsing once it has arrived.
                    val angle = ((-90f + sweep) * PI / 180f).toFloat()
                    val dot = Offset(center.x + radius * cos(angle), center.y + radius * sin(angle))
                    val settled = if (r >= 1f) pulse else 0f
                    drawCircle(Magenta.copy(alpha = .30f + .25f * settled), (7f + 2.5f * settled) * u, dot)
                    drawCircle(Color.White, 4.4f * u, dot)
                }
                // The "R" springs in from a little smaller, a little lower.
                val l = letter.value
                if (l > 0f) {
                    val s = .6f + .4f * l
                    translate(top = (1f - l) * 8f * u) {
                        scale(s, s, pivot = center) {
                            translate(left = (-18f - 1.5f) * u, top = -18f * u) {
                                scale(u, u, pivot = Offset.Zero) {
                                    drawPath(letterPath, Brush.linearGradient(listOf(Color.White, Color(0xFFD9E6FF)),
                                        start = Offset(42f, 37f), end = Offset(69f, 71f)), alpha = l.coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(30.dp))
            val t = title.value
            Text(
                "RMusic",
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (10f - 8f * t).sp,
                color = Color.White,
                modifier = Modifier.graphicsLayer { alpha = t * (1f - e); translationY = (1f - t) * 40f }
            )
            Text(
                "Hecho para escuchar",
                fontSize = 15.sp,
                color = Color.White.copy(alpha = .7f),
                modifier = Modifier.padding(top = 6.dp).graphicsLayer {
                    alpha = (t * 1.4f - .4f).coerceIn(0f, 1f) * (1f - e); translationY = (1f - t) * 60f
                }
            )
        }
    }
}
