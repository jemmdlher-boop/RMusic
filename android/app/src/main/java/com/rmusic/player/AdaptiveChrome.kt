package com.rmusic.player

import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/**
 * How much room the floating controls (navigation bar and mini player) take, from the user's
 * activity: full while they touch, scroll or type; a slim icon-only capsule after a few quiet
 * seconds; and a small handle after a while longer. Any touch brings them back at once.
 */
internal enum class ChromeLevel { FULL, COMPACT, HANDLE }

internal class AdaptiveChromeState {
    var level by mutableStateOf(ChromeLevel.FULL)
        internal set
    // A plain field, not state: touches arrive dozens of times a second while scrolling and must
    // not redraw anything; only a change of [level] does.
    @Volatile internal var lastTouch = android.os.SystemClock.elapsedRealtime()

    /** Called on every touch anywhere in the app. */
    fun touched() {
        lastTouch = android.os.SystemClock.elapsedRealtime()
        if (level != ChromeLevel.FULL) level = ChromeLevel.FULL
    }
}

private const val COMPACT_AFTER_MS = 3_500L
private const val HANDLE_AFTER_MS = 9_000L

/**
 * The adaptive controls' state. [enabled] off (the setting, a screen reader, or a screen where they
 * must stay put) keeps everything at full size.
 */
@Composable
internal fun rememberAdaptiveChrome(enabled: Boolean): AdaptiveChromeState {
    val state = remember { AdaptiveChromeState() }
    val context = LocalContext.current
    // With TalkBack the controls never shrink: they must stay where the user found them.
    val screenReader = remember(context) {
        runCatching { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }.getOrDefault(false)
    }
    val active = enabled && !screenReader
    LaunchedEffect(active) {
        state.touched()
        if (!active) return@LaunchedEffect
        while (true) {
            val quiet = android.os.SystemClock.elapsedRealtime() - state.lastTouch
            val wanted = when {
                quiet >= HANDLE_AFTER_MS -> ChromeLevel.HANDLE
                quiet >= COMPACT_AFTER_MS -> ChromeLevel.COMPACT
                else -> ChromeLevel.FULL
            }
            if (state.level != wanted) state.level = wanted
            delay(300)
        }
    }
    return state
}

/** Sees every touch on the screen without taking it from the views below. */
internal fun Modifier.watchTouches(state: AdaptiveChromeState): Modifier = pointerInput(state) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial)
            state.touched()
        }
    }
}
