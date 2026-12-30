package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.R
import kotlin.math.roundToInt

private const val FULL_TURN = 360f
private const val QUARTER_TURN = 90
private const val HALF_QUARTER = 45f

/** The arrow moves in steps of this many degrees, so that a banner is not redrawn on every fix. */
private const val ARROW_STEP_DEG = 5f

/** Where a place is from a driver: one of four sides, which is as much as a word can say. */
internal enum class Side(
    @param:StringRes val label: Int,
) {
    Ahead(R.string.place_ahead),
    Right(R.string.place_right),
    Behind(R.string.place_behind),
    Left(R.string.place_left),
}

internal fun sideOf(turnDeg: Float): Side = Side.entries[((turnDeg + HALF_QUARTER) / QUARTER_TURN).toInt() % Side.entries.size]

/**
 * Where the thing to head for is, as a banner shows it. The arrow moves in steps, so that a
 * banner is not redrawn on every position. The side is read from the angle itself: read from
 * the step, it would be named a little before the vehicle has turned that far.
 */
internal data class Toward(
    val arrowDeg: Float,
    val side: Side,
)

internal fun toward(turnDeg: Float): Toward = Toward(arrowStep(turnDeg), sideOf(turnDeg))

/** The turn as the arrow shows it: the nearest step. */
internal fun arrowStep(turnDeg: Float): Float = (turnDeg / ARROW_STEP_DEG).roundToInt() * ARROW_STEP_DEG % FULL_TURN

/**
 * On a trip straight to a place: an arrow to the place, turned from the way the vehicle points,
 * and how far it is. There is no road known to it, so there is no turn to show.
 */
@Composable
internal fun PlaceBanner(
    /** Null until the vehicle has moved enough for the way it faces to be known. */
    toward: Toward?,
    distanceText: String,
    modifier: Modifier = Modifier,
) {
    val hud = LocalHudColors.current
    val straight = stringResource(R.string.straight_line)
    val side = toward?.let { stringResource(it.side.label) }
    val spoken = listOfNotNull(side, distanceText, straight).joinToString(", ")
    Surface(
        color = hud.surface,
        contentColor = hud.onSurface,
        shape = MaterialTheme.shapes.large,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            if (toward != null) TowardArrow(toward.arrowDeg, hud.onSurface, Modifier.size(bannerSignSize()))
            Column {
                Text(
                    distanceText,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    autoSize = distanceAutoSize(),
                )
                Text(straight, fontSize = 20.sp, color = hud.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** An arrow turned to where the thing to head for is, from the way the vehicle moves. */
@Composable
internal fun TowardArrow(
    turnDeg: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val turn = arrowStep(turnDeg)
    Canvas(modifier) {
        val stroke = Stroke(width = size.minDimension * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val center = Offset(size.width / 2, size.height / 2)
        rotate(turn, center) {
            val top = size.height * 0.14f
            val head = size.minDimension * 0.24f
            val arrow =
                Path().apply {
                    moveTo(center.x, size.height * 0.88f)
                    lineTo(center.x, top)
                    moveTo(center.x - head, top + head)
                    lineTo(center.x, top)
                    lineTo(center.x + head, top + head)
                }
            drawPath(arrow, color, style = stroke)
        }
    }
}

/** Off the route on the way to a charger, before the way there is known: an arrow back to the line would mislead. */
@Composable
internal fun NoWayYetBanner(modifier: Modifier = Modifier) {
    val hud = LocalHudColors.current
    Surface(
        color = hud.surface,
        contentColor = hud.onSurface,
        shape = MaterialTheme.shapes.large,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            stringResource(R.string.ev_way_yet),
            fontSize = 20.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
