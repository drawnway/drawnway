package app.drawnway.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

// A figure has its own colors, by day and by night. The white around it keeps it off a dark map.
private val EDGE_WHITE = Color(0xFFFFFFFF)
private val CLOTH = Color(0xFF27303F)
private val FACE = Color(0xFFD8D3E6)
private val SACK = Color(0xFFC79F63)
private val SACK_TIE = Color(0xFF8A6A3A)

private val MOUTH = Stroke(1.8f, cap = StrokeCap.Round)

private const val EDGE = 3f

/** How far the eyes turn. */
private const val GLANCE = 1.6f

/** A cartoon thief standing on the origin, 62 high, who watches [lookingAt], told from the eyes. */
internal fun DrawScope.thief(lookingAt: Offset) {
    figure(EDGE, EDGE_WHITE)
    figure(0f, null)
    for (y in floatArrayOf(-25f, -18f, -11f)) drawLine(CLOTH, Offset(-12f, y), Offset(12f, y), 3.5f)
    // The mask, and the eyes in it.
    drawRoundRect(CLOTH, Offset(-14f, -45f), Size(28f, 10f), CornerRadius(5f))
    val far = lookingAt.getDistance()
    val glance = if (far > 0f) lookingAt / far * GLANCE else Offset.Zero
    for (x in floatArrayOf(-5.5f, 5.5f)) {
        drawCircle(EDGE_WHITE, 3.6f, Offset(x, -40f))
        drawCircle(CLOTH, 1.8f, Offset(x, -40f) + glance)
    }
    drawArc(CLOTH, 20f, 140f, false, Offset(-4f, -35f), Size(8f, 4f), style = MOUTH)
}

/** The shapes of the figure, [grown] on every side, each in its color or all in [only]. */
private fun DrawScope.figure(
    grown: Float,
    only: Color?,
) {
    // The sack over the shoulder, behind the rest.
    drawCircle(only ?: SACK, 13f + grown, Offset(20f, -20f))
    drawLine(only ?: SACK_TIE, Offset(12f, -31f), Offset(17f, -34f), 5f + 2 * grown, StrokeCap.Round)
    for (x in floatArrayOf(-6f, 6f)) {
        drawLine(only ?: CLOTH, Offset(x, -6f), Offset(x, -1f), 7f + 2 * grown, StrokeCap.Round)
    }
    drawRoundRect(only ?: EDGE_WHITE, Offset(-13f - grown, -30f - grown), Size(26f + 2 * grown, 25f + 2 * grown), CornerRadius(8f + grown))
    drawCircle(only ?: FACE, 14f + grown, Offset(0f, -40f))
    // The hat covers the head from the mask up, with a bobble.
    drawArc(only ?: CLOTH, 180f, 180f, true, Offset(-15f - grown, -57f - grown), Size(30f + 2 * grown, 26f + 2 * grown))
    drawCircle(only ?: CLOTH, 3.5f + grown, Offset(0f, -58f))
}

/** The sign that closes a street, with its middle at [at]. */
internal fun DrawScope.noEntry(
    colors: ArtColors,
    at: Offset,
) {
    drawLine(colors.ink, at, at + Offset(0f, 22f), 3f, StrokeCap.Round)
    drawCircle(EDGE_WHITE, 11f, at)
    drawCircle(colors.avoided, 9.5f, at)
    drawLine(EDGE_WHITE, at - Offset(5f, 0f), at + Offset(5f, 0f), 3.5f, StrokeCap.Round)
}
