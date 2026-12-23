package app.drawnway.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.graphics.drawscope.Stroke as Pen

private const val SCENE_MS = 1_100
private const val LEAVE_MS = 340

/** The app shows itself after this long even if it is still getting ready. */
private const val WAIT_AT_MOST_MS = 1_500L

/** With animations off the finished picture stands this long, enough to read the name. */
private const val STILL_MS = 700L

private const val FRAMES_BEHIND = 3

/** The scene is on screen after these frames, and the app starts to be put together under it. */
private const val FRAMES_FIRST = 2

private const val LEAVE_SCALE = 0.35f

// When each part of the scene plays, as shares of it.
private const val STREETS_LIT = 0.75f
private const val LIFT_FROM = 0.05f
private const val LIFT_TO = 0.55f
private const val MARK_DRAWN = 0.4f
private const val NAME_FROM = 0.18f
private const val NAME_TO = 0.9f

private val Arrive = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val Write = CubicBezierEasing(0.45f, 0f, 0.25f, 1f)

private val StreetBlue = Color(0xFF1D3B55)
private val AvenueBlue = Color(0xFF28506F)
private val Teal = Color(0xFF5EEAD4)

/**
 * What is seen while the app gets ready. It takes over from the launch screen of the system with
 * the mark in the same spot, lights the streets around it, writes the name with the pen of the
 * route, and dives into the map. A tap skips it.
 *
 * The app is put together under it from [onDrawn] on, as soon as the scene shows, so that the map
 * loads while the name is written and not after it. [ready] says that the app is there to be shown.
 */
@Composable
internal fun Opening(
    ready: Boolean,
    onDrawn: () -> Unit,
    onDone: () -> Unit,
) {
    val art = remember { OpeningArt() }
    val scene = remember { Animatable(0f) }
    val leaving = remember { Animatable(0f) }
    val isReady by rememberUpdatedState(ready)
    val drawn by rememberUpdatedState(onDrawn)
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(Unit) {
        launch {
            repeat(FRAMES_FIRST) { withFrameNanos { } }
            drawn()
        }
        scene.animateTo(1f, tween(SCENE_MS, easing = LinearEasing))
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) delay(STILL_MS)
        withTimeoutOrNull(WAIT_AT_MOST_MS) { snapshotFlow { isReady }.first { it } }
        // The first frames of the app are the slow ones. They pass behind the finished picture.
        repeat(FRAMES_BEHIND) { withFrameNanos { } }
        leaving.animateTo(1f, tween(LEAVE_MS, easing = FastOutLinearInEasing))
        done()
    }
    Spacer(
        Modifier
            .fillMaxSize()
            .clearAndSetSemantics { }
            .pointerInput(Unit) { detectTapGestures { done() } }
            .graphicsLayer {
                alpha = 1f - leaving.value
                scaleX = 1f + LEAVE_SCALE * leaving.value
                scaleY = scaleX
            }.background(Navy)
            .drawWithCache {
                val scratch = Path()
                onDrawBehind {
                    val now = scene.value
                    drawStreets(art, Arrive.transform(partOf(now, 0f, STREETS_LIT)))
                    val lift = Arrive.transform(partOf(now, LIFT_FROM, LIFT_TO)) * MARK_LIFT.toPx()
                    translate(top = -lift) { drawMark(art, scratch, partOf(now, 0f, MARK_DRAWN)) }
                    drawName(art, scratch, Write.transform(partOf(now, NAME_FROM, NAME_TO)))
                }
            },
    )
}

private val MARK_LIFT = 58.dp
private val NAME_DROP = 56.dp
private val NAME_ON_SCREEN = 252.dp

private const val NAME_BED = NAME_PEN * 3

private const val STREETS_SIZE = 1000f
private const val STREET_PEN = 5f
private const val AVENUE_PEN = 11f

/** The streets light up outwards from the middle and fade towards the edges of the screen. */
private fun DrawScope.drawStreets(
    art: OpeningArt,
    lit: Float,
) {
    if (lit <= 0f) return
    val size = maxOf(size.width, size.height)
    val zoom = size / STREETS_SIZE
    val reach = STREETS_SIZE * 0.62f * lit
    withTransform({
        translate((this@drawStreets.size.width - size) / 2, (this@drawStreets.size.height - size) / 2)
        scale(zoom, zoom, Offset.Zero)
    }) {
        val middle = Offset(STREETS_SIZE / 2, STREETS_SIZE / 2)
        val street = Brush.radialGradient(listOf(StreetBlue, StreetBlue, Color.Transparent), middle, reach)
        val avenue = Brush.radialGradient(listOf(AvenueBlue, StreetBlue, Color.Transparent), middle, reach)
        for (path in art.streets) drawPath(path, street, style = Pen(STREET_PEN))
        for (path in art.avenues) drawPath(path, avenue, style = Pen(AVENUE_PEN))
    }
}

// The same numbers as in ic_splash_animated.xml, so that the mark does not jump when the
// launch screen of the system goes.
private val MARK_CANVAS = 240.dp
private const val MARK_LEFT = 50.47f
private const val MARK_TOP = 52.97f
private const val MARK_SCALE = 0.277f
private const val ROUTE_PEN = 48f
private const val ROUTE_BED = 84f
private const val RING_RADIUS = 30f
private const val RING_PEN = 16f
private const val ARROW_TURN = 48f
private const val ARROW_SCALE = 1.25f
private const val ARROW_EDGE = 9f
private val RING = Offset(110f, 404f)
private val GREEN_TO = Offset(414f, 56f)
private val ARROW_AT = Offset(362f, 104f)

/** The system has already drawn the mark from Android 12 on. Before it, the scene draws it. */
private fun DrawScope.drawMark(
    art: OpeningArt,
    scratch: Path,
    drawing: Float,
) {
    val drawn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 1f else drawing
    val corner = center - Offset(MARK_CANVAS.toPx() / 2, MARK_CANVAS.toPx() / 2)
    val dot = density
    withTransform({
        translate(corner.x, corner.y)
        scale(dot, dot, Offset.Zero)
        translate(MARK_LEFT, MARK_TOP)
        scale(MARK_SCALE, MARK_SCALE, Offset.Zero)
    }) {
        // The streets pass behind the mark, not through it.
        drawPath(art.route.path, Navy, style = Pen(ROUTE_BED, cap = StrokeCap.Round, join = StrokeJoin.Round))
        art.route.upTo(drawn, scratch)
        val green = Brush.linearGradient(listOf(BrandGreen, Teal), RING, GREEN_TO)
        drawPath(scratch, green, style = Pen(ROUTE_PEN, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(Navy, RING_RADIUS, RING)
        drawCircle(BrandGreen, RING_RADIUS, RING, style = Pen(RING_PEN))
        withTransform({
            translate(ARROW_AT.x, ARROW_AT.y)
            rotate(ARROW_TURN, Offset.Zero)
            scale(ARROW_SCALE * drawn, ARROW_SCALE * drawn, Offset.Zero)
        }) {
            drawPath(art.arrow, Color.White)
            drawPath(art.arrow, Navy, style = Pen(ARROW_EDGE, join = StrokeJoin.Round))
        }
    }
}

private fun DrawScope.drawName(
    art: OpeningArt,
    scratch: Path,
    written: Float,
) {
    if (written <= 0f) return
    val zoom = NAME_ON_SCREEN.toPx() / NAME_WIDTH
    val shares = strokeShares(art.name.map { it.length }, written)
    translate(center.x - NAME_ON_SCREEN.toPx() / 2, center.y + NAME_DROP.toPx() - NAME_HEIGHT * zoom / 2) {
        scale(zoom, zoom, Offset.Zero) {
            // A dark bed under each letter keeps the streets from running into it.
            for ((stroke, share) in art.name.zip(shares)) drawWritten(stroke, share, scratch, Navy, NAME_BED)
            for ((stroke, share) in art.name.zip(shares)) drawWritten(stroke, share, scratch, Color.White, NAME_PEN)
        }
    }
}

private fun DrawScope.drawWritten(
    stroke: Stroke,
    share: Float,
    scratch: Path,
    color: Color,
    width: Float,
) {
    if (share <= 0f) return
    stroke.upTo(share, scratch)
    drawPath(scratch, color, style = Pen(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
