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
private const val ART_WIDTH = 200f
private const val ART_HEIGHT = 140f
internal const val ART_RATIO = ART_WIDTH / ART_HEIGHT

/** The colors of a picture, all from the theme, so it follows night and the clear colors. */
private data class ArtColors(
    val card: Color,
    val ink: Color,
    val faint: Color,
    val route: Color,
    val accent: Color,
    val alert: Color,
    val hud: Color,
    val onHud: Color,
    val caution: Color,
)

/** A flat schematic of what a step tells of. It is decoration: the text says it all. */
@Composable
internal fun GuideArt(
    page: GuidePage,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val hud = LocalHudColors.current
    val colors =
        ArtColors(
            card = scheme.surface,
            ink = scheme.onSurfaceVariant,
            faint = scheme.outlineVariant,
            route = LocalRouteColor.current,
            accent = scheme.primary,
            alert = scheme.error,
            hud = hud.surface,
            onHud = hud.onSurface,
            caution = hud.warning,
        )
    Canvas(modifier) {
        scale(size.width / ART_WIDTH, pivot = Offset.Zero) {
            when (page) {
                GuidePage.Route -> routeFile(colors)
                GuidePage.Place -> placeSearch(colors)
                GuidePage.Follow -> followLine(colors)
                GuidePage.Alerts -> roadAlerts(colors)
                GuidePage.Offline -> offlineMap(colors)
                GuidePage.Yours -> ownChoices(colors)
            }
        }
    }
}

/** A line through the points given as x and y pairs, rounded at its turns. */
private fun DrawScope.line(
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

/** A file, and the line it holds laid out on the map. */
private fun DrawScope.routeFile(colors: ArtColors) {
    block(colors.card, 18f, 34f, 52f, 70f)
    line(colors.ink, 3f, 18f, 42f, 18f, 34f, 56f, 34f, 70f, 48f, 70f, 104f, 18f, 104f, 18f, 42f)
    line(colors.ink, 3f, 56f, 34f, 56f, 48f, 70f, 48f)
    line(colors.route, 4f, 29f, 90f, 39f, 72f, 49f, 80f, 59f, 62f)
    line(colors.ink, 3f, 82f, 70f, 100f, 70f)
    line(colors.ink, 3f, 94f, 64f, 100f, 70f, 94f, 76f)
    line(colors.route, 7f, 116f, 112f, 134f, 80f, 158f, 90f, 166f, 52f, 182f, 30f)
    drawCircle(colors.ink, 7f, Offset(116f, 112f))
    drawCircle(colors.accent, 9f, Offset(182f, 30f))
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

/** The turn banner, the line to follow, and a vehicle that left it being pointed back. */
private fun DrawScope.followLine(colors: ArtColors) {
    block(colors.hud, 20f, 10f, 160f, 34f)
    line(colors.onHud, 4f, 38f, 37f, 38f, 22f, 52f, 22f)
    line(colors.onHud, 4f, 47f, 17f, 52f, 22f, 47f, 27f)
    line(colors.onHud, 6f, 66f, 22f, 120f, 22f)
    line(colors.onHud, 4f, 66f, 34f, 150f, 34f)
    line(colors.route, 8f, 70f, 134f, 70f, 92f, 112f, 56f, 180f, 56f)
    line(colors.alert, 3f, 138f, 108f, 100f, 74f, dashed = true)
    line(colors.alert, 3f, 100f, 84f, 100f, 74f, 111f, 73f)
    drawCircle(colors.card, 14f, Offset(146f, 114f))
    line(colors.ink, 5f, 140f, 119f, 146f, 107f, 152f, 119f)
}

/** A road with a camera and a traffic light beside it, and a speed dial. */
private fun DrawScope.roadAlerts(colors: ArtColors) {
    line(colors.faint, 30f, 100f, 150f, 100f, -10f)
    line(colors.route, 7f, 100f, 134f, 100f, 14f)
    block(colors.card, 24f, 30f, 46f, 30f)
    drawCircle(colors.ink, 9f, Offset(47f, 45f), style = Stroke(4f))
    line(colors.ink, 4f, 47f, 60f, 47f, 86f)
    block(colors.hud, 138f, 16f, 24f, 60f)
    drawCircle(colors.alert, 7f, Offset(150f, 29f))
    drawCircle(colors.caution, 7f, Offset(150f, 46f))
    drawCircle(colors.accent, 7f, Offset(150f, 63f))
    line(colors.ink, 4f, 150f, 76f, 150f, 92f)
    drawCircle(colors.card, 24f, Offset(46f, 112f))
    drawCircle(colors.alert, 24f, Offset(46f, 112f), style = Stroke(5f))
    line(colors.ink, 4f, 46f, 112f, 58f, 102f)
}

/** A phone that holds the map, beside a signal that is struck out. */
private fun DrawScope.offlineMap(colors: ArtColors) {
    block(colors.card, 36f, 10f, 76f, 120f)
    drawRoundRect(colors.ink, Offset(36f, 10f), Size(76f, 120f), CornerRadius(8f), style = Stroke(3f))
    line(colors.faint, 5f, 42f, 50f, 106f, 50f)
    line(colors.faint, 5f, 42f, 92f, 106f, 92f)
    line(colors.faint, 5f, 74f, 18f, 74f, 122f)
    line(colors.route, 6f, 50f, 112f, 50f, 92f, 74f, 92f, 74f, 50f, 96f, 30f)
    for (height in 1..3) {
        val x = 128f + height * 14f
        line(colors.ink, 7f, x, 84f, x, 84f - height * 11f)
    }
    line(colors.alert, 5f, 132f, 92f, 180f, 42f)
}

/** A vehicle, the colors it comes in and the voice. */
private fun DrawScope.ownChoices(colors: ArtColors) {
    block(colors.card, 30f, 24f, 46f, 92f)
    block(colors.accent, 36f, 32f, 34f, 76f)
    block(colors.card, 41f, 48f, 24f, 16f)
    block(colors.card, 41f, 84f, 24f, 12f)
    listOf(colors.route, colors.caution, colors.alert, colors.ink).forEachIndexed { index, color ->
        drawCircle(color, 10f, Offset(102f + index * 24f, 46f))
    }
    line(colors.ink, 4f, 98f, 86f, 108f, 86f, 120f, 76f, 120f, 108f, 108f, 98f, 98f, 98f, 98f, 86f)
    line(colors.ink, 4f, 132f, 84f, 138f, 92f, 132f, 100f)
    line(colors.ink, 4f, 143f, 76f, 154f, 92f, 143f, 108f)
}
