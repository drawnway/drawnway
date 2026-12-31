package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale

/** Every picture is drawn in a box of this size and scaled to the room it gets. */
internal const val ART_WIDTH = 200f
internal const val ART_HEIGHT = 140f
internal const val ART_RATIO = ART_WIDTH / ART_HEIGHT

/** The colors of a picture, all from the theme, so it follows night and the clear colors. */
internal data class ArtColors(
    val card: Color,
    val ink: Color,
    val faint: Color,
    val route: Color,
    val accent: Color,
    val avoided: Color,
)

@Composable
internal fun artColors(): ArtColors {
    val scheme = MaterialTheme.colorScheme
    return ArtColors(
        card = scheme.surface,
        ink = scheme.onSurfaceVariant,
        faint = scheme.outlineVariant,
        route = LocalRouteColor.current,
        accent = scheme.primary,
        avoided = scheme.error,
    )
}

/** A flat schematic of what a step tells of. It is decoration: the text says it all. */
@Composable
internal fun GuideArt(
    page: GuidePage,
    /** Whether the page is the one looked at: what moves waits for it. */
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = artColors()
    when (page) {
        GuidePage.Own -> OwnRouteScene(colors, active, modifier)

        GuidePage.Avoid -> AvoidScene(colors, active, modifier)

        GuidePage.Electric -> ElectricScene(colors, active, modifier)

        GuidePage.Route -> Played(active, modifier) { routeFile(colors, it) }

        GuidePage.Place -> Still(modifier) { placeSearch(colors) }

        GuidePage.Ahead -> Played(active, modifier) { toldAhead(colors, it) }

        GuidePage.Free -> Played(active, modifier) { mapOnPhone(colors, it) }

        // It has a comparison in place of a picture.
        GuidePage.Why -> Unit
    }
}

@Composable
private fun Still(
    modifier: Modifier,
    draw: DrawScope.() -> Unit,
) = Canvas(modifier) { scale(size.width / ART_WIDTH, pivot = Offset.Zero, block = draw) }

/** A picture that moves once the page is come to, and stays at its end. */
@Composable
private fun Played(
    active: Boolean,
    modifier: Modifier,
    draw: DrawScope.(part: Float) -> Unit,
) {
    val play = rememberPlay(active, Unit)
    Still(modifier) { draw(play.value) }
}

/** A line through the points given as x and y pairs, rounded at its turns. */
internal fun DrawScope.line(
    color: Color,
    width: Float,
    vararg points: Float,
    dashed: Boolean = false,
) {
    val path = Path()
    path.moveTo(points[0], points[1])
    for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
    val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 8f)) else null
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash))
}

private fun DrawScope.block(
    color: Color,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
) = drawRoundRect(color, Offset(left, top), Size(width, height), CornerRadius(8f))

private val FILE_WAY = listOf(Offset(116f, 112f), Offset(134f, 80f), Offset(158f, 90f), Offset(166f, 52f), Offset(182f, 30f))
private val PHONE_WAY = listOf(Offset(84f, 114f), Offset(84f, 72f), Offset(112f, 72f), Offset(112f, 32f))

/** By this part of the play what is brought to the phone is there, and the vehicle sets off. */
private const val BROUGHT_BY = 0.45f

/** A file, and the line it holds laid out on the map and followed. */
private fun DrawScope.routeFile(
    colors: ArtColors,
    part: Float,
) {
    block(colors.card, 18f, 34f, 52f, 70f)
    line(colors.ink, 3f, 18f, 42f, 18f, 34f, 56f, 34f, 70f, 48f, 70f, 104f, 18f, 104f, 18f, 42f)
    line(colors.ink, 3f, 56f, 34f, 56f, 48f, 70f, 48f)
    line(colors.route, 4f, 29f, 90f, 39f, 72f, 49f, 80f, 59f, 62f)
    line(colors.ink, 3f, 82f, 70f, 100f, 70f)
    line(colors.ink, 3f, 94f, 64f, 100f, 70f, 94f, 76f)
    val way = measured(cornersThrough(FILE_WAY))
    routeUpTo(way, between(part, 0f, BROUGHT_BY), colors)
    drawCircle(colors.ink, 7f, FILE_WAY.first())
    drawCircle(colors.accent, 9f, FILE_WAY.last())
    vehicle(way, between(part, BROUGHT_BY, 1f), colors)
}

/** A phone that the map comes to, and that then needs nothing more to follow the way. */
private fun DrawScope.mapOnPhone(
    colors: ArtColors,
    part: Float,
) {
    block(colors.ink, 62f, 8f, 76f, 124f)
    block(colors.card, 66f, 16f, 68f, 108f)
    for (y in floatArrayOf(44f, 72f, 100f)) line(colors.faint, 5f, 71f, y, 129f, y)
    for (x in floatArrayOf(84f, 112f)) line(colors.faint, 5f, x, 24f, x, 116f)
    val way = measured(cornersThrough(PHONE_WAY))
    routeUpTo(way, 1f, colors)
    drawCircle(colors.accent, 8f, PHONE_WAY.last())
    vehicle(way, between(part, BROUGHT_BY, 1f), colors)
    val badge = Offset(140f, 112f)
    val brought = between(part, 0f, BROUGHT_BY)
    if (brought < 1f) {
        drawCircle(colors.card, 17f, badge)
        drawCircle(colors.faint, 15f, badge, style = Stroke(4f))
        drawArc(colors.accent, -90f, 360f * brought, false, badge - Offset(15f, 15f), Size(30f, 30f), style = Stroke(4f))
        line(colors.ink, 3f, 140f, 105f, 140f, 118f)
        line(colors.ink, 3f, 135f, 113f, 140f, 118f, 145f, 113f)
    } else {
        drawCircle(colors.accent, 17f, badge)
        line(colors.card, 4f, 132f, 112f, 138f, 118f, 148f, 106f)
    }
}

/** A search box over a few streets, with a way to the place found. */
private fun DrawScope.placeSearch(colors: ArtColors) {
    for (y in floatArrayOf(66f, 100f)) line(colors.faint, 8f, 16f, y, 184f, y)
    for (x in floatArrayOf(48f, 100f, 152f)) line(colors.faint, 8f, x, 50f, x, 128f)
    block(colors.card, 20f, 14f, 160f, 28f)
    drawCircle(colors.ink, 6f, Offset(36f, 27f), style = Stroke(3f))
    line(colors.ink, 3f, 40f, 31f, 45f, 36f)
    line(colors.faint, 5f, 56f, 28f, 130f, 28f)
    line(colors.route, 7f, 48f, 118f, 48f, 100f, 100f, 100f, 100f, 66f, 152f, 66f)
    drawCircle(colors.ink, 7f, Offset(48f, 118f))
    drawCircle(colors.accent, 11f, Offset(152f, 66f))
    drawCircle(colors.card, 4f, Offset(152f, 66f))
}
