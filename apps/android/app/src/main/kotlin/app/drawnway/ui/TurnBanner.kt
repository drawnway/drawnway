package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.R
import app.drawnway.core.NextTurn
import app.drawnway.core.Sign

/** The next maneuver: a sign, how far it is, and where it leads. */
@Composable
fun TurnBanner(next: NextTurn, offRoute: Boolean, modifier: Modifier = Modifier) {
    val hud = LocalHudColors.current
    val background = if (offRoute) hud.warning else hud.surface
    val foreground = if (offRoute) hud.onWarning else hud.onSurface
    val secondary = if (offRoute) hud.onWarning else hud.secondary
    val distance = formatDistance(next.distanceM)
    val where = when {
        offRoute -> stringResource(R.string.off_route)
        next.sign == Sign.ARRIVE -> stringResource(R.string.then_arrive)
        else -> next.street
    }
    val spoken = listOfNotNull(stringResource(signLabel(next.sign)), distance, where).joinToString(", ")
    Surface(
        color = background,
        contentColor = foreground,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            SignIcon(next.sign, foreground, Modifier.size(64.dp))
            Column {
                Text(distance, fontSize = 40.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (where != null) {
                    Text(where, fontSize = 20.sp, color = secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** What the sign means, for a screen reader: the drawing alone says nothing to it. */
@StringRes
private fun signLabel(sign: Sign): Int = when (sign) {
    Sign.DEPART -> R.string.sign_depart
    Sign.STRAIGHT -> R.string.sign_straight
    Sign.U_TURN -> R.string.sign_u_turn
    Sign.SHARP_LEFT -> R.string.sign_sharp_left
    Sign.LEFT -> R.string.sign_left
    Sign.SLIGHT_LEFT -> R.string.sign_slight_left
    Sign.SLIGHT_RIGHT -> R.string.sign_slight_right
    Sign.RIGHT -> R.string.sign_right
    Sign.SHARP_RIGHT -> R.string.sign_sharp_right
    Sign.KEEP_LEFT -> R.string.sign_keep_left
    Sign.KEEP_RIGHT -> R.string.sign_keep_right
    Sign.MERGE -> R.string.sign_merge
    Sign.RAMP -> R.string.sign_ramp
    Sign.EXIT -> R.string.sign_exit
    Sign.ROUNDABOUT -> R.string.sign_roundabout
    Sign.ARRIVE -> R.string.sign_arrive
}

/** An arrow turned the way the driver turns. Roundabouts and the arrival get their own shape. */
@Composable
private fun SignIcon(sign: Sign, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(width = size.minDimension * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val center = Offset(size.width / 2, size.height / 2)
        when (sign) {
            Sign.ARRIVE -> {
                drawCircle(color, radius = size.minDimension * 0.34f, center = center, style = stroke)
                drawCircle(color, radius = size.minDimension * 0.14f, center = center)
            }
            Sign.ROUNDABOUT -> {
                drawCircle(color, radius = size.minDimension * 0.24f, center = center, style = stroke)
                drawLine(color, Offset(center.x, size.height * 0.26f), Offset(center.x, size.height * 0.04f), stroke.width, StrokeCap.Round)
            }
            else -> rotate(arrowAngle(sign), center) {
                val top = size.height * 0.14f
                val head = size.minDimension * 0.24f
                val arrow = Path().apply {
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
}

private fun arrowAngle(sign: Sign): Float = when (sign) {
    Sign.U_TURN -> 180f
    Sign.SHARP_LEFT -> -135f
    Sign.LEFT -> -90f
    Sign.SLIGHT_LEFT, Sign.KEEP_LEFT -> -40f
    Sign.SLIGHT_RIGHT, Sign.KEEP_RIGHT, Sign.RAMP, Sign.EXIT -> 40f
    Sign.RIGHT -> 90f
    Sign.SHARP_RIGHT -> 135f
    Sign.DEPART, Sign.STRAIGHT, Sign.MERGE, Sign.ROUNDABOUT, Sign.ARRIVE -> 0f
}
