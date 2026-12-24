package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput

private val ROAD = listOf(Offset(18f, 116f), Offset(66f, 78f), Offset(120f, 104f), Offset(182f, 60f))

/** Of the whole route, what the battery loses. */
private const val USED = 0.6f
private const val FULL = 1f
private const val LOW = 0.45f
private const val CHARGED = 0.75f

/** Where the charger is along the route, and the part of the play the vehicle stands there. */
private const val CHARGER_AT = 0.5f
private const val STANDS_FROM = 0.4f
private const val STANDS_TO = 0.6f

/** Below this the battery is drawn in the color of a warning. */
private const val NEARLY_EMPTY = 0.25f

/** A moment of the drive: how much of the route is behind, and what is left in the battery. */
internal data class ElectricMoment(
    val travelled: Float,
    val battery: Float,
)

/** The drive at [part] of the play. One that starts low stands at the charger on its way. */
internal fun electricMoment(
    part: Float,
    low: Boolean,
): ElectricMoment =
    when {
        !low -> {
            ElectricMoment(part, FULL - USED * part)
        }

        part <= STANDS_FROM -> {
            val travelled = part / STANDS_FROM * CHARGER_AT
            ElectricMoment(travelled, LOW - USED * travelled)
        }

        part <= STANDS_TO -> {
            val came = LOW - USED * CHARGER_AT
            ElectricMoment(CHARGER_AT, came + (CHARGED - came) * (part - STANDS_FROM) / (STANDS_TO - STANDS_FROM))
        }

        else -> {
            val since = (part - STANDS_TO) / (1f - STANDS_TO) * (1f - CHARGER_AT)
            ElectricMoment(CHARGER_AT + since, CHARGED - USED * since)
        }
    }

/** A drive that empties the battery, and with a low one the charger on the way. A tap changes between the two. */
@Composable
internal fun ElectricScene(
    colors: ArtColors,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    var low by remember { mutableStateOf(true) }
    val play = rememberPlay(active, low)
    val route = remember { measured(curveThrough(ROAD)) }
    Canvas(modifier.pointerInput(Unit) { detectTapGestures { low = !low } }) {
        scale(size.width / ART_WIDTH, pivot = Offset.Zero) {
            for (y in floatArrayOf(66f, 112f)) line(colors.faint, 6f, 0f, y, ART_WIDTH, y)
            for (x in floatArrayOf(44f, 100f, 156f)) line(colors.faint, 6f, x, 48f, x, ART_HEIGHT)
            routeUpTo(route, 1f, colors)
            drawCircle(colors.accent, 9f, ROAD.last())
            if (low) charger(colors, route.getPosition(route.length * CHARGER_AT) - Offset(0f, 24f))
            val now = electricMoment(play.value, low)
            vehicle(route, now.travelled, colors)
            battery(colors, now.battery)
        }
    }
}

/** The battery, filled as far as [level]. The length of the bar tells it, and not only its color. */
private fun DrawScope.battery(
    colors: ArtColors,
    level: Float,
) {
    val corner = Offset(62f, 12f)
    val room = Size(70f, 24f)
    drawRoundRect(colors.card, corner, room, CornerRadius(6f))
    drawRoundRect(colors.ink, corner, room, CornerRadius(6f), Stroke(3f))
    line(colors.ink, 4f, 137f, 20f, 137f, 28f)
    val color = if (level < NEARLY_EMPTY) colors.avoided else colors.accent
    drawRoundRect(color, corner + Offset(4f, 4f), Size((room.width - 8f) * level, room.height - 8f), CornerRadius(3f))
}

/** The sign of a charger: a bolt in a disc. */
private fun DrawScope.charger(
    colors: ArtColors,
    at: Offset,
) {
    drawCircle(colors.card, 13f, at)
    drawCircle(colors.accent, 13f, at, style = Stroke(3f))
    line(colors.accent, 3f, at.x + 2f, at.y - 7f, at.x - 4f, at.y + 1f, at.x + 4f, at.y - 1f, at.x - 2f, at.y + 7f)
}
