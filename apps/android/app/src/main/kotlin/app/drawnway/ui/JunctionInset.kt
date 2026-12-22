package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.drawnway.core.JunctionView

private val INSET_SIZE = 140.dp
private val INSET_PADDING = 8.dp

// Shares of the side of the picture.
private const val NODE_HEIGHT = 0.58f
private const val ARM_LENGTH = 0.44f
private const val WAY_IN_END = 0.96f
private const val OTHER_WIDTH = 0.085f
private const val TAKEN_WIDTH = 0.13f
private const val HEAD_LENGTH = 0.17f
private const val HEAD_HALF_WIDTH = 0.14f

/** The junction to draw, if any. Written by [JunctionQuery] beside the map, read by [JunctionInset]. */
@Stable
class JunctionState {
    var view by mutableStateOf<JunctionView?>(null)
}

/**
 * The roads of a hard junction seen from above, the way in at the bottom and the road to take
 * in the route color, wider and with an arrow, so color is not the only sign of it. It says
 * nothing the turn banner does not, so a screen reader skips it.
 */
@Composable
internal fun JunctionInset(
    junction: JunctionState,
    modifier: Modifier = Modifier,
) {
    val view = junction.view ?: return
    val hud = LocalHudColors.current
    val route = LocalRouteColor.current
    Surface(
        color = hud.surface,
        contentColor = hud.onSurface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 6.dp,
        modifier = modifier.clearAndSetSemantics { },
    ) {
        Canvas(Modifier.size(INSET_SIZE).padding(INSET_PADDING)) {
            drawJunction(view, route, hud.secondary)
        }
    }
}

private fun DrawScope.drawJunction(
    view: JunctionView,
    takenColor: Color,
    otherColor: Color,
) {
    val side = size.minDimension
    val node = Offset(size.width / 2, size.height * NODE_HEIGHT)
    val ends =
        view.branches.map { branch ->
            val (x, y) = branchOffset(branch.turnDeg, side * ARM_LENGTH)
            branch.taken to node + Offset(x, y)
        }
    // The others first, so the way to take lies over them where they are close.
    ends.filterNot { it.first }.forEach { (_, end) ->
        drawLine(otherColor, node, end, side * OTHER_WIDTH, StrokeCap.Round)
    }
    val end = ends.firstOrNull { it.first }?.second ?: return
    val along = (end - node) / (end - node).getDistance()
    val base = end - along * (side * HEAD_LENGTH)
    val way =
        Path().apply {
            moveTo(node.x, size.height * WAY_IN_END)
            lineTo(node.x, node.y)
            lineTo(base.x, base.y)
        }
    drawPath(way, takenColor, style = Stroke(side * TAKEN_WIDTH, cap = StrokeCap.Butt, join = StrokeJoin.Round))
    val across = Offset(-along.y, along.x) * (side * HEAD_HALF_WIDTH)
    val head =
        Path().apply {
            moveTo(end.x, end.y)
            lineTo(base.x + across.x, base.y + across.y)
            lineTo(base.x - across.x, base.y - across.y)
            close()
        }
    drawPath(head, takenColor)
}
