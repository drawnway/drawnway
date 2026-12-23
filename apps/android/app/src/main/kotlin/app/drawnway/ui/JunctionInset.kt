package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/** The meters the height of the picture covers, and where on it the junction is. */
private const val SHOWN_M = 130f
private const val NODE_HEIGHT = 0.6f

// Widths in meters, wider than the roads are, to be read at a glance.
private const val MAJOR_M = 11f
private const val MINOR_M = 8f
private const val EDGE_M = 1.6f
private const val ROUTE_M = 9f
private const val HEAD_LENGTH_M = 19f
private const val HEAD_HALF_WIDTH_M = 13f

/** How much is left of the color of a road that only passes by. */
private const val PASSING_BY = 0.28f

/** The same of a road that meets the route. In its full color it would be as light as the route. */
private const val MEETING = 0.5f

/** The junction to draw, if any, and where. Written beside the map, read by [JunctionInset]. */
@Stable
internal class JunctionState {
    /** Written by [JunctionQuery]. */
    var view by mutableStateOf<JunctionPicture?>(null)

    /** Written by [JunctionPlace]. Null while the picture would cover the route ahead. */
    var place by mutableStateOf<PicturePlace?>(null)

    /** The top edge on the screen the picture hangs from, as wide as it may use. Written by [JunctionInset]. */
    var slot by mutableStateOf(Rect.Zero)
}

/**
 * A hard junction from above, close up, with the way in at the bottom. The way to take lies over
 * the other roads, wider, outlined and with an arrow, so color is not the only sign of it. It
 * says nothing the turn banner does not, so a screen reader skips it.
 */
@Composable
internal fun JunctionInset(
    junction: JunctionState,
    clearColors: Boolean,
    modifier: Modifier = Modifier,
) {
    val view = junction.view ?: return
    val hud = LocalHudColors.current
    // It lies on navy in the day too, unlike the route on the map.
    val route = routeColorOnNavy(clearColors)
    val meeting = lerp(hud.surface, hud.secondary, MEETING)
    val passing = lerp(hud.surface, hud.secondary, PASSING_BY)
    val place = junction.place
    Box(
        // The sides are those of the map, which is not mirrored for a language read from the right.
        contentAlignment = if (place?.side == PictureSide.Left) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight,
        modifier =
            modifier
                .fillMaxWidth()
                .onGloballyPositioned { junction.slot = Rect(it.positionInRoot(), Size(it.size.width.toFloat(), 0f)) }
                .clearAndSetSemantics { },
    ) {
        if (place != null) {
            Surface(
                color = hud.surface,
                contentColor = hud.onSurface,
                shape = RoundedCornerShape(20.dp),
                shadowElevation = 6.dp,
                modifier = Modifier.width(with(LocalDensity.current) { place.widthPx.toDp() }).aspectRatio(PICTURE_SHAPE),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    clipRect { drawJunction(view, JunctionColors(route, meeting, passing, hud.surface)) }
                }
            }
        }
    }
}

private class JunctionColors(
    val route: Color,
    val road: Color,
    val passing: Color,
    val edge: Color,
)

private fun DrawScope.drawJunction(
    view: JunctionPicture,
    colors: JunctionColors,
) {
    val meter = size.height / SHOWN_M
    val node = Offset(size.width / 2, size.height * NODE_HEIGHT)

    fun at(spot: Spot): Offset = node + Offset(spot.x, spot.y) * meter

    fun line(
        spots: List<Offset>,
        color: Color,
        width: Float,
    ) {
        val path = Path()
        spots.forEachIndexed { index, spot -> if (index == 0) path.moveTo(spot.x, spot.y) else path.lineTo(spot.x, spot.y) }
        drawPath(path, color, style = Stroke(width * meter, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    // Roads of one height run into each other. The outline of a higher one over them shows a bridge.
    view.layers.forEach { layer ->
        val drawn = layer.map { road -> Triple(road.line.map(::at), if (road.major) MAJOR_M else MINOR_M, road.joined) }
        drawn.forEach { (spots, width) -> line(spots, colors.edge, width + 2 * EDGE_M) }
        drawn.forEach { (spots, width, joined) -> line(spots, if (joined) colors.road else colors.passing, width) }
    }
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
}
