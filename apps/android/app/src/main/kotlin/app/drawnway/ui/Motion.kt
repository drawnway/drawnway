package app.drawnway.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

private const val ENTER_MS = 260

/** What leaves is gone before what comes has settled: the eye follows one thing. */
private const val EXIT_MS = 120

/** How much of the width a page travels. The rest of the way is told by the fade. */
private const val TRAVEL = 5

/** How much of the height a screen over another rises. */
private const val RISE = 12

/** Fast at first and settling with no bounce. */
private val Settling = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/**
 * Changes from one page to another: a deeper one comes from the end, and going back it leaves the
 * way it came. With the animations of the phone switched off the change is at once.
 */
@Composable
internal fun <T> PageSlide(
    page: T,
    /** How deep in the menu a page is. */
    depth: (T) -> Int,
    modifier: Modifier = Modifier,
    /** Pages with the same key are one page whose content changed, which does not move. */
    key: (T) -> Any? = { it },
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = page,
        modifier = modifier,
        transitionSpec = { sliding(forward = depth(targetState) >= depth(initialState)) },
        contentKey = key,
        label = "page",
    ) { content(it) }
}

private fun <T> AnimatedContentTransitionScope<T>.sliding(forward: Boolean): ContentTransform {
    val side = if (forward) 1 else -1
    val enter = slideInHorizontally(tween(ENTER_MS, easing = Settling)) { side * it / TRAVEL } + fadeIn(tween(ENTER_MS, easing = Settling))
    val exit = slideOutHorizontally(tween(EXIT_MS)) { -side * it / (2 * TRAVEL) } + fadeOut(tween(EXIT_MS))
    return (enter togetherWith exit) using SizeTransform(clip = false)
}

/** A screen that comes over the one below it, from a little lower, and leaves faster than it came. */
@Composable
internal fun OverScreen(
    shown: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = shown,
        enter = slideInVertically(tween(ENTER_MS, easing = Settling)) { it / RISE } + fadeIn(tween(ENTER_MS, easing = Settling)),
        exit = slideOutVertically(tween(EXIT_MS)) { it / RISE } + fadeOut(tween(EXIT_MS)),
        label = "over",
    ) { content() }
}
