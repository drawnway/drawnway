package app.drawnway.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

// A warning sign has its own colors, by day and by night, as the ones on the map.
private val SIGN = Color(0xFFFBC02D)
private val SIGN_INK = Color(0xFF263238)
private val WATER = Color(0xFF0288D1)

private const val ROAD_Y = 98f
private const val ROAD_WIDTH = 26f
private const val HOLE_X = 66f
private const val FLOOD_X = 142f

/** Each sign is there well before the vehicle, which is what the page tells of. */
private const val HOLE_TOLD_BY = 0.12f
private const val FLOOD_TOLD_BY = 0.35f
private const val COMES_IN = 0.1f

/** A hole and a street under water, each with its sign up before the vehicle comes to it. */
internal fun DrawScope.toldAhead(
    colors: ArtColors,
    part: Float,
) {
    line(colors.faint, ROAD_WIDTH, 0f, ROAD_Y, ART_WIDTH, ROAD_Y)
    rain(colors)
    drawOval(colors.ink, Offset(HOLE_X - 9f, ROAD_Y + 2f), Size(18f, 7f))
    for (y in floatArrayOf(ROAD_Y - 7f, ROAD_Y + 1f, ROAD_Y + 9f)) wave(FLOOD_X - 24f, y)
    val way = measured(cornersThrough(listOf(Offset(14f, ROAD_Y), Offset(ART_WIDTH - 14f, ROAD_Y))))
    routeUpTo(way, part, colors)
    sign(Offset(HOLE_X, 52f), between(part, HOLE_TOLD_BY, HOLE_TOLD_BY + COMES_IN)) {
        drawLine(SIGN_INK, Offset(HOLE_X, 45f), Offset(HOLE_X, 55f), 4f, StrokeCap.Round)
        drawCircle(SIGN_INK, 2.4f, Offset(HOLE_X, 61.5f))
    }
    sign(Offset(FLOOD_X, 52f), between(part, FLOOD_TOLD_BY, FLOOD_TOLD_BY + COMES_IN)) {
        for (y in floatArrayOf(53f, 60f)) wave(FLOOD_X - 8f, y, waves = 2, width = 8f)
    }
    vehicle(way, part, colors)
}

/** A warning triangle around [at], that grows into its place, with what it tells of [inside]. */
private fun DrawScope.sign(
    at: Offset,
    there: Float,
    inside: DrawScope.() -> Unit,
) {
    if (there <= 0f) return
    val half = 21f * there
    val triangle =
        Path().apply {
            moveTo(at.x, at.y - half)
            lineTo(at.x + half, at.y + half * 0.8f)
            lineTo(at.x - half, at.y + half * 0.8f)
            close()
        }
    drawPath(triangle, SIGN_INK, style = Stroke(6f, join = StrokeJoin.Round))
    drawPath(triangle, SIGN, style = Stroke(2f, join = StrokeJoin.Round))
    drawPath(triangle, SIGN)
    if (there == 1f) inside()
}

private fun DrawScope.wave(
    x: Float,
    y: Float,
    waves: Int = 4,
    width: Float = 12f,
) {
    val path = Path().apply { moveTo(x, y) }
    repeat(waves) { at ->
        val from = x + at * width
        path.quadraticTo(from + width / 4, y - width / 3, from + width / 2, y)
        path.quadraticTo(from + width * 3 / 4, y + width / 3, from + width, y)
    }
    drawPath(path, WATER, style = Stroke(3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** It falls beside the sign, not over it. */
private fun DrawScope.rain(colors: ArtColors) {
    for ((x, y) in RAIN) drawLine(colors.ink, Offset(x, y), Offset(x - 4f, y + 10f), 2.5f, StrokeCap.Round)
}

private val RAIN = listOf(112f to 14f, 126f to 6f, 142f to 12f, 158f to 6f, 174f to 14f, 108f to 40f, 180f to 40f)
