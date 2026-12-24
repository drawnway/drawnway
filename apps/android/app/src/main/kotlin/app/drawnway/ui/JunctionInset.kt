package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics

/** A close look: the meters the height of the picture covers, and where on it the junction is. */
private const val SHOWN_M = 100f
private const val NODE_HEIGHT = 0.62f

/** Corners are rounded this much, as roads are. */
private const val CORNER_M = 6f

// Widths in meters, wider than the roads are, to be read at a glance.
private const val MAJOR_M = 10f
private const val MINOR_M = 7f
private const val EDGE_M = 1.3f
private const val ROUTE_M = 8f
private const val HEAD_LENGTH_M = 14f
private const val HEAD_HALF_WIDTH_M = 10f

/** The dot on the place to turn. */
private const val DOT_M = 2.6f

/** How much is left of the color of a road that only passes by. */
private const val PASSING_BY = 0.34f

/** The same of a road that meets the route. In its full color it would be as light as the route. */
private const val MEETING = 0.78f

/** How much darker than the banner the ground is, for the roads to stand out. */
private const val GROUND = 0.35f

/** How much is left of the color of the route past the arrow. */
private const val BEYOND = 0.6f

/** The junction to draw, if any. Written beside the map by [JunctionQuery], read by the banner. */
@Stable
internal class JunctionState {
    var view by mutableStateOf<JunctionPicture?>(null)

    /** Whether the map itself is looking at the junction from close up. */
    var closeUp by mutableStateOf(false)
}

/**
 * A hard junction from above, close up, with the way in at the bottom. The way to take lies over
 * the other roads, wider, outlined and with an arrow, so color is not the only sign of it. It is
 * a part of the turn banner and says nothing the banner does not, so a screen reader skips it.
 */
@Composable
internal fun JunctionInset(
    view: JunctionPicture,
    clearColors: Boolean,
    modifier: Modifier = Modifier,
) {
    val hud = LocalHudColors.current
    // It lies on navy in the day too, unlike the route on the map.
    val route = routeColorOnNavy(clearColors)
    val ground = lerp(hud.surface, Color.Black, GROUND)
    val meeting = lerp(ground, hud.secondary, MEETING)
    val passing = lerp(ground, hud.secondary, PASSING_BY)
    Canvas(modifier.background(ground).clearAndSetSemantics { }) {
        clipRect { drawJunction(view, JunctionColors(route, meeting, passing, ground, hud.onSurface, lerp(ground, route, BEYOND))) }
    }
}

private class JunctionColors(
    val route: Color,
    val road: Color,
    val passing: Color,
    val edge: Color,
    val dot: Color,
    /** Of the route past the arrow, fainter than the way to take now. */
    val beyond: Color,
)

private fun DrawScope.drawJunction(
    view: JunctionPicture,
    colors: JunctionColors,
) {
    val meter = size.height / SHOWN_M
    val node = Offset(size.width / 2, size.height * NODE_HEIGHT)
    val bend = PathEffect.cornerPathEffect(CORNER_M * meter)

    fun at(spot: Spot): Offset = node + Offset(spot.x, spot.y) * meter

    fun line(
        spots: List<Offset>,
        color: Color,
        width: Float,
    ) {
        val path = Path()
        spots.forEachIndexed { index, spot -> if (index == 0) path.moveTo(spot.x, spot.y) else path.lineTo(spot.x, spot.y) }
        drawPath(path, color, style = Stroke(width * meter, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = bend))
    }
    // Roads of one height run into each other. The outline of a higher one over them shows a bridge.
    view.layers.forEach { layer ->
        val drawn = layer.map { road -> Triple(road.line.map(::at), if (road.major) MAJOR_M else MINOR_M, road.joined) }
        drawn.forEach { (spots, width) -> line(spots, colors.edge, width + 2 * EDGE_M) }
        drawn.forEach { (spots, width, joined) -> line(spots, if (joined) colors.road else colors.passing, width) }
    }
    val beyond = view.beyond.map(::at)
    line(beyond, colors.edge, ROUTE_M + 2 * EDGE_M)
    line(beyond, colors.beyond, ROUTE_M)
    val way = view.route.map(::at)
    val end = way.lastOrNull() ?: return
    // The arrow points along the last stretch, not along the last few centimeters.
    val from = way.lastOrNull { (end - it).getDistance() >= HEAD_LENGTH_M * meter / 2 } ?: return
    val along = (end - from) / (end - from).getDistance()
    val across = Offset(-along.y, along.x) * (HEAD_HALF_WIDTH_M * meter)
    val head =
        Path().apply {
            val tip = end + along * (HEAD_LENGTH_M * meter)
            moveTo(tip.x, tip.y)
            lineTo(end.x + across.x, end.y + across.y)
            lineTo(end.x - across.x, end.y - across.y)
            close()
        }
    line(way, colors.edge, ROUTE_M + 2 * EDGE_M)
    drawPath(head, colors.edge, style = Stroke(2 * EDGE_M * meter, join = StrokeJoin.Round))
    line(way, colors.route, ROUTE_M)
    drawPath(head, colors.route)
    drawCircle(colors.edge, (DOT_M + EDGE_M) * meter, node)
    drawCircle(colors.dot, DOT_M * meter, node)
}
