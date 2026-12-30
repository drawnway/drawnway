package app.drawnway.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.atan2

private const val PLAY_MS = 2_600
private const val ROUTE_WIDTH = 7f

/** The part of the play in which the line is drawn. The vehicle follows it in the rest. */
private const val DRAWN_BY = 0.45f

private val OWN_START = Offset(20f, 118f)
private val OWN_END = Offset(180f, 24f)
private val OWN_BENDS = listOf(Offset(48f, 50f), Offset(118f, 98f))

/** Clear of the edges, so that a line pulled there is still seen. */
private const val MARGIN = 14f

private val STRAIGHT_ON = listOf(Offset(18f, 112f), Offset(182f, 112f))
private val WAY_ROUND =
    listOf(Offset(18f, 112f), Offset(40f, 112f), Offset(40f, 28f), Offset(160f, 28f), Offset(160f, 112f), Offset(182f, 112f))

/**
 * A line drawn by hand and then followed, past the shorter way beside it. A tap pulls the line to
 * where it lands. It plays once [active], and stays at its end: with animations off, only that is seen.
 */
@Composable
internal fun OwnRouteScene(
    colors: ArtColors,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    var bends by remember { mutableStateOf(OWN_BENDS) }
    val play = rememberPlay(active, bends)
    val route = remember(bends) { measured(curveThrough(listOf(OWN_START) + bends + OWN_END)) }
    Canvas(
        modifier.pointerInput(Unit) {
            detectTapGestures { tap ->
                val at = tap / (size.width / ART_WIDTH)
                bends = listOf(Offset(at.x.coerceIn(MARGIN, ART_WIDTH - MARGIN), at.y.coerceIn(MARGIN, ART_HEIGHT - MARGIN)))
            }
        },
    ) {
        scale(size.width / ART_WIDTH, pivot = Offset.Zero) {
            for (y in floatArrayOf(34f, 72f, 110f)) line(colors.faint, 6f, 0f, y, ART_WIDTH, y)
            for (x in floatArrayOf(36f, 84f, 132f, 176f)) line(colors.faint, 6f, x, 0f, x, ART_HEIGHT)
            line(colors.ink, 3f, OWN_START.x, OWN_START.y, OWN_END.x, OWN_END.y, dashed = true)
            val drawn = (play.value / DRAWN_BY).coerceAtMost(1f)
            routeUpTo(route, drawn, colors)
            for (bend in bends) drawCircle(colors.card, 3f, bend)
            drawCircle(colors.accent, 9f, OWN_END)
            if (drawn < 1f) {
                drawCircle(colors.accent, 10f, route.getPosition(route.length * drawn), style = Stroke(3f))
            } else {
                vehicle(route, (play.value - DRAWN_BY) / (1f - DRAWN_BY), colors)
            }
        }
    }
}

/**
 * A street with a thief on it, and the route that goes around once the street is avoided. A tap
 * puts the street on the list or takes it off, to see both ways.
 */
@Composable
internal fun AvoidScene(
    colors: ArtColors,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    var avoided by remember { mutableStateOf(true) }
    val play = rememberPlay(active, avoided)
    val route = remember(avoided) { measured(cornersThrough(if (avoided) WAY_ROUND else STRAIGHT_ON)) }
    Canvas(modifier.pointerInput(Unit) { detectTapGestures { avoided = !avoided } }) {
        scale(size.width / ART_WIDTH, pivot = Offset.Zero) {
            for (y in floatArrayOf(28f, 112f)) line(colors.faint, 12f, 0f, y, ART_WIDTH, y)
            for (x in floatArrayOf(40f, 160f)) line(colors.faint, 12f, x, 0f, x, ART_HEIGHT)
            if (avoided) line(colors.avoided, 5f, 56f, 112f, 144f, 112f, dashed = true)
            routeUpTo(route, play.value, colors)
            drawCircle(colors.accent, 9f, STRAIGHT_ON.last())
            val vehicleAt = route.getPosition(route.length * play.value)
            translate(100f, 114f) { thief(lookingAt = vehicleAt - Offset(100f, 74f)) }
            if (avoided) noEntry(colors, Offset(62f, 90f))
            vehicle(route, play.value, colors)
        }
    }
}

/** From 0 to 1 each time the page is come to or [scene] changes. */
@Composable
internal fun rememberPlay(
    active: Boolean,
    scene: Any,
): Animatable<Float, *> {
    val play = remember { Animatable(0f) }
    LaunchedEffect(active, scene) {
        if (!active) return@LaunchedEffect
        play.snapTo(0f)
        play.animateTo(1f, tween(PLAY_MS, easing = LinearEasing))
    }
    return play
}

internal fun measured(path: Path) = PathMeasure().apply { setPath(path, false) }

/** A smooth line through all of [points]. */
internal fun curveThrough(points: List<Offset>): Path =
    Path().apply {
        moveTo(points.first().x, points.first().y)
        for (index in 0 until points.lastIndex) {
            val from = points[index]
            val to = points[index + 1]
            val before = points.getOrElse(index - 1) { from }
            val after = points.getOrElse(index + 2) { to }
            val leave = from + (to - before) / 6f
            val arrive = to - (after - from) / 6f
            cubicTo(leave.x, leave.y, arrive.x, arrive.y, to.x, to.y)
        }
    }

internal fun cornersThrough(points: List<Offset>): Path =
    Path().apply {
        moveTo(points.first().x, points.first().y)
        for (point in points.drop(1)) lineTo(point.x, point.y)
    }

/** A way that is not driven. */
internal fun DrawScope.dashes(
    way: PathMeasure,
    colors: ArtColors,
) {
    val whole = Path()
    way.getSegment(0f, way.length, whole, true)
    drawPath(whole, colors.ink, style = Stroke(3f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 7f))))
}

internal fun DrawScope.routeUpTo(
    route: PathMeasure,
    part: Float,
    colors: ArtColors,
    width: Float = ROUTE_WIDTH,
) {
    val seen = Path()
    route.getSegment(0f, route.length * part, seen, true)
    drawPath(seen, colors.route, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The arrow of the map, [part] of the way along the route and pointing along it. */
internal fun DrawScope.vehicle(
    route: PathMeasure,
    part: Float,
    colors: ArtColors,
) {
    val along = route.length * part.coerceIn(0f, 1f)
    val at = route.getPosition(along)
    val ahead = route.getTangent(along)
    val arrow = cornersThrough(listOf(Offset(11f, 0f), Offset(-8f, -8f), Offset(-4f, 0f), Offset(-8f, 8f))).apply { close() }
    translate(at.x, at.y) {
        rotate(Math.toDegrees(atan2(ahead.y, ahead.x).toDouble()).toFloat(), Offset.Zero) {
            drawPath(arrow, colors.card, style = Stroke(5f, join = StrokeJoin.Round))
            drawPath(arrow, colors.accent)
        }
    }
}
