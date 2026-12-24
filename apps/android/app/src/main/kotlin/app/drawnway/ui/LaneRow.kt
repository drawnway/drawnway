package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.Lane
import app.drawnway.core.LaneArrow
import kotlin.math.cos
import kotlin.math.sin

private val LANE_WIDTH = 40.dp
private val LANE_HEIGHT = 40.dp
private val LANE_GAP = 4.dp
private const val DIM = 0.35f

/** One lane as it is drawn: the arrows it is not taken for, and the one to follow from it. */
internal data class DrawnLane(
    val dim: List<LaneArrow>,
    val lit: LaneArrow?,
)

/** The lanes before the next maneuver, left to right. Compared by value, so a new fix with the same lanes redraws nothing. */
@Immutable
internal data class LaneRowModel(
    val lanes: List<DrawnLane> = emptyList(),
) {
    /** The lanes to use, counted from the left starting at one. */
    val usable: List<Int> get() = lanes.mapIndexedNotNull { index, lane -> (index + 1).takeIf { lane.lit != null } }
}

internal fun laneRowOf(lanes: List<Lane>): LaneRowModel =
    LaneRowModel(lanes.map { lane -> DrawnLane(lane.arrows.filter { it != lane.useArrow }, lane.useArrow) })

/** What a screen reader says of the row. Null when no lane is told to be used. */
@Composable
internal fun LaneRowModel.spoken(): String? =
    usable.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.lanes_spoken, it.joinToString(", "), lanes.size) }

/** A row of lane arrows. The lanes are on the road as they are drawn, so the row is never mirrored. */
@Composable
internal fun LaneRow(
    model: LaneRowModel,
    color: Color,
) {
    if (model.lanes.isEmpty()) return
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(LANE_GAP),
            modifier =
                Modifier
                    .padding(start = 20.dp, end = 20.dp, bottom = 12.dp)
                    .widthIn(max = (LANE_WIDTH + LANE_GAP) * model.lanes.size)
                    .fillMaxWidth(),
        ) {
            // Each takes an equal share, so that many lanes get narrower and none is cut off.
            for (lane in model.lanes) {
                Canvas(Modifier.weight(1f).height(LANE_HEIGHT)) {
                    if (lane.lit == null && lane.dim.isEmpty()) drawBareLane(color.copy(alpha = DIM))
                    lane.dim.forEach { drawLaneArrow(it, color.copy(alpha = DIM)) }
                    lane.lit?.let { drawLaneArrow(it, color) }
                }
            }
        }
    }
}

private const val MERGE = 25f
private const val SLIGHT = 45f
private const val SIDE = 90f
private const val SHARP = 135f
private const val BACK = 180f

/** Degrees clockwise from straight ahead that the head of an arrow points to. */
internal fun laneAngle(arrow: LaneArrow): Float =
    when (arrow) {
        LaneArrow.THROUGH -> 0f
        LaneArrow.SLIGHT_LEFT -> -SLIGHT
        LaneArrow.LEFT -> -SIDE
        LaneArrow.SHARP_LEFT -> -SHARP
        LaneArrow.SLIGHT_RIGHT -> SLIGHT
        LaneArrow.RIGHT -> SIDE
        LaneArrow.SHARP_RIGHT -> SHARP
        LaneArrow.U_TURN -> BACK
        LaneArrow.MERGE_LEFT -> -MERGE
        LaneArrow.MERGE_RIGHT -> MERGE
    }

private const val STROKE_SHARE = 0.09f
private const val FOOT = 0.94f
private const val BEND = 0.52f
private const val REACH = 0.38f
private const val HEAD = 0.2f
private const val HEAD_SPREAD = 145f
private const val U_WIDTH = 0.32f
private const val U_TOP = 0.2f

/** The unit step of an angle clockwise from up, on a screen whose second axis points down. */
private fun towards(degrees: Float): Offset {
    val radians = Math.toRadians(degrees.toDouble())
    return Offset(sin(radians).toFloat(), -cos(radians).toFloat())
}

private fun DrawScope.drawBareLane(color: Color) {
    val x = size.width / 2
    drawLine(color, Offset(x, size.height * FOOT), Offset(x, size.height * BEND), size.minDimension * STROKE_SHARE, StrokeCap.Round)
}

private fun DrawScope.drawLaneArrow(
    arrow: LaneArrow,
    color: Color,
) {
    val stroke = size.minDimension * STROKE_SHARE
    val foot = Offset(size.width / 2, size.height * FOOT)
    val line = { from: Offset, to: Offset -> drawLine(color, from, to, stroke, StrokeCap.Round) }
    val tip =
        if (arrow == LaneArrow.U_TURN) {
            val top = Offset(foot.x, size.height * U_TOP)
            val over = Offset(foot.x - size.minDimension * U_WIDTH, top.y)
            line(foot, top)
            line(top, over)
            Offset(over.x, size.height * BEND).also { line(over, it) }
        } else {
            val bend = Offset(foot.x, size.height * BEND)
            line(foot, bend)
            (bend + towards(laneAngle(arrow)) * (size.minDimension * REACH)).also { line(bend, it) }
        }
    for (side in listOf(-HEAD_SPREAD, HEAD_SPREAD)) {
        line(tip, tip + towards(laneAngle(arrow) + side) * (size.minDimension * HEAD))
    }
}
