package app.drawnway.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp

private val FROM = Offset(22f, 96f)
private val TO = Offset(78f, 16f)

/** Where both the small streets and the avenue are taken from. */
private val FIRST_CORNER = 22f to 88f

/** The wide street of the first scene, and those round the others in the second. */
private val AVENUE = floatArrayOf(8f, 110f, 8f, 26f, 100f, 26f)
private const val AVENUE_WIDTH = 16f
private val OUTER = floatArrayOf(6f, 110f, 6f, 5f, 94f, 5f, 94f, 110f)
private const val OUTER_WIDTH = 4f
private const val GOAL = 7f

/** The part of the play by which the way is found, and from which it is driven. */
private const val FOUND_BY = 0.4f

private const val FIRST_WAY_AT = 0.05f
private const val WAY_EVERY = 0.15f
private const val WAY_TAKES = 0.2f
private const val FEW = 2

/** How far the ways not on top are toned down, so each is told from the first. */
private const val TONED = 0.4f

/** The ways of the scenes about wider streets and more ways, measured once. */
internal class WayLines {
    val zigzag = way(FIRST_CORNER, 50f to 88f, 50f to 56f, 78f to 56f)
    val avenue = way(FIRST_CORNER, 8f to 88f, 8f to 26f, 78f to 26f)
    val all =
        listOf(
            way(22f to 56f, 50f to 56f, 50f to 26f, 78f to 26f),
            way(FIRST_CORNER, 78f to 88f),
            way(FIRST_CORNER, 6f to 88f, 6f to 5f, 78f to 5f),
            way(22f to 26f, 78f to 26f),
            way(FIRST_CORNER, 94f to 88f, 94f to 26f, 78f to 26f),
        )
    val few = all.take(FEW)

    private fun way(vararg corners: Pair<Float, Float>) =
        measured(cornersThrough(listOf(FROM) + corners.map { (x, y) -> Offset(x, y) } + TO))
}

/** How much of the way at [index] is drawn at [part] of the play. */
internal fun wayShown(
    part: Float,
    index: Int,
): Float {
    val from = FIRST_WAY_AT + index * WAY_EVERY
    return between(part, from, from + WAY_TAKES)
}

/** An avenue beside the small streets, on both sides: only the way taken differs. */
internal fun DrawScope.widerStreets(
    way: PathMeasure,
    part: Float,
    colors: ArtColors,
) {
    line(colors.faint, AVENUE_WIDTH, *AVENUE)
    if (part >= FOUND_BY) return follow(way, between(part, FOUND_BY, 1f), colors)
    routeUpTo(way, part / FOUND_BY, colors)
    drawCircle(colors.accent, GOAL, TO)
}

/** The ways offered before setting off, one after another. The first stays on top. */
internal fun DrawScope.moreWays(
    ways: List<PathMeasure>,
    part: Float,
    colors: ArtColors,
) {
    // Streets round the others, for ways that keep well apart, on both sides.
    line(colors.faint, OUTER_WIDTH, *OUTER)
    val toned = colors.copy(route = lerp(colors.route, colors.card, TONED))
    for (index in ways.lastIndex downTo 1) routeUpTo(ways[index], wayShown(part, index), toned, width = OUTER_WIDTH)
    routeUpTo(ways.first(), wayShown(part, 0), colors)
    drawCircle(colors.accent, GOAL, TO)
    vehicle(ways.first(), 0f, colors)
}

/** The [faster] way comes up here too, and the line is followed past it. */
internal fun DrawScope.lineKept(
    line: PathMeasure,
    faster: PathMeasure?,
    part: Float,
    colors: ArtColors,
) {
    if (faster != null) dashes(faster, colors)
    follow(line, part, colors)
}
