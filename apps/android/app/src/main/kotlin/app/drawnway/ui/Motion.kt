package app.drawnway.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import app.drawnway.R

private const val ENTER_MS = 260

/** What leaves is gone before what comes has settled: the eye follows one thing. */
private const val EXIT_MS = 120

/** A deeper page leaves over the one below it. */
private const val BACK_MS = 200

/** The page below moves by a fourth of the width, so it reads as further away. */
private const val BELOW = 4

/** How much of the height a screen over another rises. */
private const val RISE = 12

/** Fast at first and settling with no bounce. */
private val Settling = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/**
 * Changes from one page to another: a deeper one comes from the end over the one it was opened
 * from, and going back it leaves the way it came. Pages are opaque and never fade, or the words of
 * both would be read at once. With the animations of the phone switched off the change is at once.
 */
@Composable
internal fun <T> PageSlide(
    page: T,
    /** How deep in the menu a page is. */
    depth: (T) -> Int,
    modifier: Modifier = Modifier,
    /** Pages with the same key are one page whose content changed, which does not move. */
    key: (T) -> Any? = { it },
    /** What a deeper page is drawn on. */
    color: Color = MaterialTheme.colorScheme.surface,
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = page,
        modifier = modifier.clipToBounds(),
        transitionSpec = { sliding(depth(initialState), depth(targetState)) },
        contentKey = key,
        label = "page",
    ) { Box(if (depth(it) > 0) Modifier.background(color) else Modifier) { content(it) } }
}

private fun <T> AnimatedContentTransitionScope<T>.sliding(
    from: Int,
    to: Int,
): ContentTransform {
    val change =
        if (to >= from) {
            slideInHorizontally(tween(ENTER_MS, easing = Settling)) { it } togetherWith
                slideOutHorizontally(tween(ENTER_MS, easing = Settling)) { -it / BELOW }
        } else {
            slideInHorizontally(tween(BACK_MS, easing = Settling)) { -it / BELOW } togetherWith
                slideOutHorizontally(tween(BACK_MS, easing = Settling)) { it }
        }
    // The deeper page is the one on top, coming and going.
    change.targetContentZIndex = to.toFloat()
    return change using SizeTransform(clip = false)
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

/** What opens under a row and closes back into it. Two of them, one closing as the other opens, read as one move. */
@Composable
internal fun Reveal(
    shown: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = shown,
        enter = expandVertically(tween(ENTER_MS, easing = Settling), Alignment.Top) + fadeIn(tween(ENTER_MS, easing = Settling)),
        exit = shrinkVertically(tween(BACK_MS, easing = Settling), Alignment.Top) + fadeOut(tween(EXIT_MS)),
        label = "reveal",
    ) { Column { content() } }
}

/** The arrow of a row that opens, turning as it does. */
@Composable
internal fun OpenChevron(
    open: Boolean,
    modifier: Modifier = Modifier,
) {
    // The arrow is mirrored with the screen, and then opens the other way round.
    val down = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val turn by animateFloatAsState(if (open) OPEN_CHEVRON * down else 0f, tween(BACK_MS, easing = Settling), label = "chevron")
    Icon(painterResource(R.drawable.ic_chevron), contentDescription = null, modifier.size(24.dp).graphicsLayer { rotationZ = turn })
}

/**
 * A page over the whole window that comes and goes as the pages of the menu do. [content] is given
 * the way to close it, and [onClosed] is told once it has left.
 */
@Composable
internal fun PageDialog(
    onClosed: () -> Unit,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    val close = { shown.targetState = false }
    val gone = shown.isIdle && !shown.currentState
    val told by rememberUpdatedState(onClosed)
    LaunchedEffect(gone) { if (gone) told() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        // The page brings its own move. With that of the system on top it would come twice.
        SideEffect { window?.setWindowAnimations(0) }
        AnimatedVisibility(
            visibleState = shown,
            enter = slideInHorizontally(tween(ENTER_MS, easing = Settling)) { it },
            exit = slideOutHorizontally(tween(BACK_MS, easing = Settling)) { it },
            label = "page dialog",
        ) { Surface(Modifier.fillMaxSize()) { content(close) } }
    }
}

/** How long a page or a sheet takes to settle where it was let go. */
internal val SettleSpec: AnimationSpec<Float> = tween(ENTER_MS, easing = Settling)
