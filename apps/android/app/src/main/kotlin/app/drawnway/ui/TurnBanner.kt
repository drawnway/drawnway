package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.R
import app.drawnway.core.NextTurn
import app.drawnway.core.Sign

/** More signs than this after the first are not taken in at a glance. */
private const val MOST_THEN = 2

/** The picture of a hard junction, across the banner, and the same in a low window. */
private val PICTURE_HEIGHT = 152.dp
private val LOW_PICTURE_HEIGHT = 112.dp
private const val LARGE_TEXT = 1.3f
private val THEN_SIZE = 28.dp

/** What the road signs say of the next maneuver: the exit to take, and where it leads. */
internal data class Signpost(
    val roundaboutExit: Int? = null,
    val exitNumber: String? = null,
    val toward: String? = null,
)

internal fun NextTurn.signpost(): Signpost = Signpost(roundaboutExit?.toInt(), exitNumber, toward)

/**
 * The next maneuver: a sign, how far it is, and where it leads. It takes plain values, so it
 * is skipped while the text on it has not changed, which is most GPS fixes.
 */
@Composable
internal fun TurnBanner(
    sign: Sign,
    distanceText: String,
    street: String?,
    offRoute: Boolean,
    /** A tap on the banner says the instruction again, and a long press the one that follows it. */
    onSay: (following: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** How far away the route is, already written, while off it. */
    offRouteBy: String? = null,
    /** While off the route, how far round to the right the nearest point of it is. */
    backToRoute: Toward? = null,
    /** What has to be done right after the turn, said and shown with it. */
    then: List<Sign> = emptyList(),
    signpost: Signpost = Signpost(),
    /** The lanes before the turn, where the map tells them. */
    lanes: LaneRowModel = LaneRowModel(),
    /** The junction of this turn from above, when it is a hard one. */
    junction: JunctionPicture? = null,
    clearColors: Boolean = false,
) {
    val hud = LocalHudColors.current
    val background = if (offRoute) hud.warning else hud.surface
    val foreground = if (offRoute) hud.onWarning else hud.onSurface
    val secondary = if (offRoute) hud.onWarning else hud.secondary
    // Off the route the next turn is not the news: the way back to the line is.
    val back = backToRoute?.takeIf { offRoute && offRouteBy != null }
    val text = bannerText(sign, distanceText, leadsTo(street, signpost), OffRoute(offRouteBy, back).takeIf { offRoute })
    val follow = if (offRoute) emptyList() else then.take(MOST_THEN)
    val spoken = (listOf(text.spoken) + follow.map { thenText(it) } + listOfNotNull(lanes.spoken())).joinToString(", ")
    val repeat = stringResource(R.string.repeat_instruction)
    val follows = stringResource(R.string.what_follows)
    AnnouncedOffRoute(offRoute, modifier) {
        Surface(
            color = background,
            contentColor = foreground,
            shape = MaterialTheme.shapes.large,
            shadowElevation = 6.dp,
            modifier =
                Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = spoken
                    role = Role.Button
                    onClick(label = repeat) {
                        onSay(false)
                        true
                    }
                    // Off the route nothing is known to follow, so nothing is offered.
                    if (!offRoute) {
                        onLongClick(label = follows) {
                            onSay(true)
                            true
                        }
                    }
                },
        ) {
            Column(Modifier.combinedClickable(onLongClick = { onSay(true) }.takeUnless { offRoute }, onClick = { onSay(false) })) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    val icon = Modifier.size(bannerSignSize())
                    if (back != null) TowardArrow(back.arrowDeg, foreground, icon) else SignIcon(sign, foreground, icon)
                    BannerWords(text, follow, offRoute, secondary, foreground)
                }
                LaneRow(lanes, foreground)
                // Off the route the junction is not the news either.
                if (junction != null && !offRoute) {
                    JunctionBand(junction, clearColors)
                }
            }
        }
    }
}

/** The distance, where the turn leads, and the maneuvers that follow it. */
@Composable
private fun RowScope.BannerWords(
    text: BannerText,
    follow: List<Sign>,
    offRoute: Boolean,
    secondary: Color,
    foreground: Color,
) {
    val crowded = LocalBannerCrowded.current
    // Over a low map the voice alone tells what follows.
    val then = if (crowded) emptyList() else follow
    // With large letters or in a narrow banner what follows would squeeze the distance.
    val below = LocalPanelBeside.current || LocalDensity.current.fontScale >= LARGE_TEXT
    Column(Modifier.weight(1f)) {
        Text(text.large, fontSize = 40.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, autoSize = distanceAutoSize())
        if (text.where != null) {
            val lines = if (crowded && !offRoute) 1 else 2
            Text(text.where, fontSize = 20.sp, color = secondary, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        if (below) ThenSigns(then, secondary, foreground, inRow = true)
    }
    if (!below) ThenSigns(then, secondary, foreground, inRow = false)
}

/** The picture of the junction across the banner, lower where the window is. */
@Composable
private fun JunctionBand(
    junction: JunctionPicture,
    clearColors: Boolean,
) {
    val height = if (LocalPanelBeside.current) LOW_PICTURE_HEIGHT else PICTURE_HEIGHT
    JunctionInset(junction, clearColors, Modifier.fillMaxWidth().height(height))
}

/** The maneuvers with no time between them and the first, in order and smaller than it. */
@Composable
private fun ThenSigns(
    signs: List<Sign>,
    labelColor: Color,
    signColor: Color,
    inRow: Boolean,
) {
    if (signs.isEmpty()) return
    val label = @Composable { Text(stringResource(R.string.then_label), fontSize = 16.sp, color = labelColor, maxLines = 1) }
    val icons = @Composable { signs.forEach { SignIcon(it, signColor, Modifier.size(THEN_SIZE)) } }
    if (inRow) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            label()
            icons()
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            label()
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { icons() }
        }
    }
}

@Composable
private fun thenText(sign: Sign): String = stringResource(R.string.then_label) + " " + stringResource(signLabel(sign))

/** What the banner says: the large line, the line under it, and both for a screen reader. */
private class BannerText(
    val large: String,
    val where: String?,
    val spoken: String,
)

/** Off the route: how far away it is, already written, and how far round to the right. */
private class OffRoute(
    val by: String?,
    val back: Toward?,
)

/** The exit and where it leads, as the signs tell them, or else the street. */
@Composable
private fun leadsTo(
    street: String?,
    signpost: Signpost,
): String? {
    val exit =
        signpost.roundaboutExit?.let { stringResource(R.string.banner_roundabout_exit, it) }
            ?: signpost.exitNumber?.let { stringResource(R.string.banner_exit, it) }
    val where = signpost.toward?.let { stringResource(R.string.banner_toward, it) } ?: street
    return listOfNotNull(exit, where).joinToString(" · ").ifEmpty { null }
}

/**
 * The words of the banner. On the route: the distance to the turn and where it leads. Off it,
 * with the way back known: how far the line is, and on which side for a screen reader.
 */
@Composable
private fun bannerText(
    sign: Sign,
    distanceText: String,
    street: String?,
    off: OffRoute?,
): BannerText {
    if (off?.by != null && off.back != null) {
        val side = stringResource(R.string.route_side, stringResource(off.back.side.label))
        val back = stringResource(R.string.back_to_route)
        return BannerText(off.by, back, "$side, ${off.by}, $back")
    }
    val where =
        when {
            off?.by != null -> stringResource(R.string.off_route_by, off.by)
            off != null -> stringResource(R.string.off_route)
            sign == Sign.ARRIVE -> stringResource(R.string.then_arrive)
            sign == Sign.STOP -> stringResource(R.string.sign_stop)
            else -> street
        }
    return BannerText(
        distanceText,
        where,
        listOfNotNull(stringResource(signLabel(sign)), distanceText, where).distinct().joinToString(", "),
    )
}

/** What the sign means, for a screen reader: the drawing alone says nothing to it. */
@StringRes
internal fun signLabel(sign: Sign): Int =
    when (sign) {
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
        Sign.KEEP_MIDDLE -> R.string.sign_keep_middle
        Sign.KEEP_RIGHT -> R.string.sign_keep_right
        Sign.MERGE -> R.string.sign_merge
        Sign.RAMP -> R.string.sign_ramp
        Sign.EXIT -> R.string.sign_exit
        Sign.ROUNDABOUT -> R.string.sign_roundabout
        Sign.ARRIVE -> R.string.sign_arrive
        Sign.STOP -> R.string.sign_stop
    }

/** An arrow turned the way the driver turns. Roundabouts and the arrival get their own shape. */
@Composable
internal fun SignIcon(
    sign: Sign,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val stroke = Stroke(width = size.minDimension * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val center = Offset(size.width / 2, size.height / 2)
        when (sign) {
            Sign.ARRIVE, Sign.STOP -> {
                drawCircle(color, radius = size.minDimension * 0.34f, center = center, style = stroke)
                drawCircle(color, radius = size.minDimension * 0.14f, center = center)
            }

            Sign.ROUNDABOUT -> {
                drawCircle(color, radius = size.minDimension * 0.24f, center = center, style = stroke)
                drawLine(color, Offset(center.x, size.height * 0.26f), Offset(center.x, size.height * 0.04f), stroke.width, StrokeCap.Round)
            }

            Sign.KEEP_MIDDLE -> {
                val top = size.height * 0.1f
                val head = size.minDimension * 0.2f
                val fork = Offset(center.x, size.height * 0.62f)
                val ways =
                    Path().apply {
                        moveTo(center.x, size.height * 0.92f)
                        lineTo(center.x, top)
                        moveTo(center.x - head, top + head)
                        lineTo(center.x, top)
                        lineTo(center.x + head, top + head)
                    }
                drawPath(ways, color, style = stroke)
                // The two ways not taken, thinner, one to each side.
                for (side in listOf(0.14f, 0.86f)) {
                    drawLine(color, fork, Offset(size.width * side, size.height * 0.36f), stroke.width / 2, StrokeCap.Round)
                }
            }

            else -> {
                rotate(arrowAngle(sign), center) {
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
    }
}

/** Degrees clockwise from straight ahead. A left sign is the mirror of its right sign. */
internal fun arrowAngle(sign: Sign): Float =
    when (sign) {
        Sign.U_TURN -> 180f
        Sign.SHARP_LEFT -> -135f
        Sign.LEFT -> -90f
        Sign.SLIGHT_LEFT, Sign.KEEP_LEFT -> -40f
        Sign.SLIGHT_RIGHT, Sign.KEEP_RIGHT, Sign.RAMP, Sign.EXIT -> 40f
        Sign.RIGHT -> 90f
        Sign.SHARP_RIGHT -> 135f
        Sign.DEPART, Sign.STRAIGHT, Sign.KEEP_MIDDLE, Sign.MERGE, Sign.ROUNDABOUT, Sign.ARRIVE, Sign.STOP -> 0f
    }
