package com.rmusic.player

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith

/** Motion shared by every transition in the app, so screens move with one rhythm. */
/** Same transition without clipping, so content may move beyond its bounds (edge-to-edge video). */
private fun ContentTransform.unclipped() = ContentTransform(targetContentEnter, initialContentExit, targetContentZIndex, SizeTransform(clip = false))

internal object Motion {
    /** Material "emphasized" curve: a quick start that settles softly. */
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    private val Exit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    const val DURATION = 380

    /** Sideways movement between sibling places (tabs, library sections): [forward] goes right. */
    fun sharedAxisX(forward: Boolean): ContentTransform {
        val direction = if (forward) 1 else -1
        val enter = slideInHorizontally(tween(DURATION, easing = Emphasized)) { it / 5 * direction } +
            fadeIn(tween(DURATION / 2, delayMillis = DURATION / 6))
        val exit = slideOutHorizontally(tween(DURATION, easing = Emphasized)) { -it / 5 * direction } + fadeOut(tween(DURATION / 3))
        return (enter togetherWith exit).unclipped()
    }

    /** Going deeper (album, settings page) and back: the new page slides over from the side. */
    fun push(forward: Boolean): ContentTransform {
        val direction = if (forward) 1 else -1
        val enter = slideInHorizontally(tween(DURATION, easing = Emphasized)) { it / 3 * direction } +
            fadeIn(tween(DURATION / 2)) + scaleIn(tween(DURATION, easing = Emphasized), initialScale = if (forward) .96f else 1.02f)
        val exit = slideOutHorizontally(tween(DURATION, easing = Emphasized)) { -it / 4 * direction } +
            fadeOut(tween(DURATION / 2)) + scaleOut(tween(DURATION, easing = Emphasized), targetScale = if (forward) 1.02f else .96f)
        return (enter togetherWith exit).unclipped()
    }

    /** A full-screen layer rising from the bottom (player) and its way back down. */
    val riseIn: EnterTransition = slideInVertically(tween(DURATION + 60, easing = Emphasized)) { it / 3 } +
        fadeIn(tween(DURATION / 2)) + scaleIn(tween(DURATION + 60, easing = Emphasized), initialScale = .94f)
    val sinkOut: ExitTransition = slideOutVertically(tween(DURATION - 60, easing = Exit)) { it / 3 } +
        fadeOut(tween(DURATION - 100)) + scaleOut(tween(DURATION - 60, easing = Exit), targetScale = .94f)

    /** A page entering from the right edge (settings) and leaving the same way. */
    val enterFromEnd: EnterTransition = slideInHorizontally(tween(DURATION, easing = Emphasized)) { it } + fadeIn(tween(DURATION / 2))
    val exitToEnd: ExitTransition = slideOutHorizontally(tween(DURATION - 60, easing = Exit)) { it } + fadeOut(tween(DURATION - 100))

    /** Cover and video swapping in the same place. */
    fun morph(): ContentTransform {
        val enter = fadeIn(tween(DURATION, delayMillis = 60)) + scaleIn(tween(DURATION + 80, easing = Emphasized), initialScale = .88f)
        val exit = fadeOut(tween(DURATION / 2)) + scaleOut(tween(DURATION, easing = Emphasized), targetScale = 1.06f)
        return (enter togetherWith exit).unclipped()
    }
}
