package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

/** Each side of the comparison is drawn in a box of this size. */
private const val SIDE_WIDTH = 100f
private const val SIDE_HEIGHT = 110f
internal const val SIDE_RATIO = SIDE_WIDTH / SIDE_HEIGHT

private val START = Offset(22f, 96f)
private val END = Offset(78f, 16f)
private val DRAWN = listOf(START, Offset(20f, 62f), Offset(52f, 76f), Offset(46f, 34f), END)
private val DECIDED = listOf(START, Offset(22f, 56f), Offset(78f, 56f), END)

private val HOME_SIDE = Offset(12f, 88f)
private val FAR_SIDE = Offset(88f, 88f)
private val ROUND = listOf(HOME_SIDE, Offset(22f, 88f), Offset(22f, 26f), Offset(78f, 26f), Offset(78f, 88f), FAR_SIDE)
private val THIEF_AT = Offset(53f, 92f)
private const val THIEF_SIZE = 0.7f

/** The part of the play by which a line is drawn, and from which the vehicle follows it. */
private const val LINE_BY = 0.4f

/** Where on the line the other app changes its mind, and when in the play. */
private const val SWAP_AT = 0.38f
private const val SWAP_FROM = 0.4f
private const val SWAP_BY = 0.55f

/** How long in the play something takes to come up. */
private const val COMES_UP = 0.1f
private const val BANNER_AT = 0.15f
private const val CARD_AT = 0.35f
private const val FORM_AT = 0.6f

/** One difference at [part] of its play: what [others] do, or what this app does. */
@Composable
internal fun DifferenceScene(
    difference: Difference,
    others: Boolean,
    colors: ArtColors,
    part: () -> Float,
    modifier: Modifier = Modifier,
) {
    // The others are all in gray: the color of the route is for the one that is the driver's own.
    val seen = if (others) colors.copy(route = colors.ink, accent = colors.ink) else colors
    val lines = remember { Lines() }
    Canvas(modifier) {
        scale(size.width / SIDE_WIDTH, pivot = Offset.Zero) {
            streets(seen)
            when (difference) {
                Difference.Way -> {
                    if (others) wayDecided(lines, part(), seen) else wayDrawn(lines, part(), seen)
                }

                Difference.Swap -> {
                    if (others) {
                        lineSwapped(lines, part(), seen, colors)
                    } else {
                        lineKept(
                            lines.drawn,
                            lines.faster.takeIf { part() >= SWAP_FROM },
                            part(),
                            seen,
                        )
                    }
                }

                Difference.Wider -> {
                    widerStreets(if (others) lines.ways.zigzag else lines.ways.avenue, part(), seen)
                }

                Difference.MoreWays -> {
                    moreWays(if (others) lines.ways.few else lines.ways.all, part(), seen)
                }

                Difference.Streets -> {
                    dangerousStreet(if (others) lines.through else lines.round, !others, part(), seen)
                }

                Difference.Ads -> {
                    if (others) coveredMap(lines, part(), seen) else follow(lines.drawn, part(), seen)
                }
            }
        }
    }
}

/** The ways of all scenes, measured once. */
private class Lines {
    val drawn = measured(curveThrough(DRAWN))
    val decided = measured(cornersThrough(DECIDED))
    val through = measured(cornersThrough(listOf(HOME_SIDE, FAR_SIDE)))
    val round = measured(cornersThrough(ROUND))

    val ways = WayLines()

    /** The faster way the line is given up for, from where the vehicle is by then. */
    val faster =
        drawn.getPosition(drawn.length * SWAP_AT).let { from ->
            measured(cornersThrough(listOf(from, Offset(END.x, from.y), END)))
        }
}

/** How far [part] of the play is between two moments of it. */
internal fun between(
    part: Float,
    from: Float,
    to: Float,
): Float = ((part - from) / (to - from)).coerceIn(0f, 1f)

private fun DrawScope.streets(colors: ArtColors) {
    for (y in floatArrayOf(26f, 56f, 88f)) line(colors.faint, 6f, 0f, y, SIDE_WIDTH, y)
    for (x in floatArrayOf(22f, 50f, 78f)) line(colors.faint, 6f, x, 0f, x, SIDE_HEIGHT)
}

internal fun DrawScope.follow(
    way: PathMeasure,
    part: Float,
    colors: ArtColors,
) {
    routeUpTo(way, 1f, colors)
    drawCircle(colors.accent, 7f, way.getPosition(way.length))
    vehicle(way, part, colors)
}

/** The way wanted is only a wish: another one is laid over it and driven. */
private fun DrawScope.wayDecided(
    lines: Lines,
    part: Float,
    colors: ArtColors,
) {
    dashes(lines.drawn, colors)
    // It comes all at once, as an answer does.
    if (part < LINE_BY / 2) return drawCircle(colors.accent, 7f, END)
    follow(lines.decided, between(part, LINE_BY, 1f), colors)
}

/** The line comes from a finger, and is then driven as it is. */
private fun DrawScope.wayDrawn(
    lines: Lines,
    part: Float,
    colors: ArtColors,
) {
    if (part >= LINE_BY) return follow(lines.drawn, between(part, LINE_BY, 1f), colors)
    val drawn = part / LINE_BY
    routeUpTo(lines.drawn, drawn, colors)
    val finger = lines.drawn.getPosition(lines.drawn.length * drawn)
    drawCircle(colors.accent.copy(alpha = 0.25f), 12f, finger)
    drawCircle(colors.accent, 6f, finger, style = Stroke(3f))
}

/** Half way the line is given up for a faster one. */
private fun DrawScope.lineSwapped(
    lines: Lines,
    part: Float,
    colors: ArtColors,
    own: ArtColors,
) {
    // Until then it is the line the driver brought.
    if (part < SWAP_FROM) return follow(lines.drawn, part / SWAP_FROM * SWAP_AT, own)
    dashes(lines.drawn, colors.copy(ink = colors.avoided))
    routeUpTo(lines.faster, between(part, SWAP_FROM, SWAP_BY), colors)
    drawCircle(colors.accent, 7f, END)
    vehicle(lines.faster, between(part, SWAP_BY, 1f), colors)
}

private fun DrawScope.dangerousStreet(
    way: PathMeasure,
    avoided: Boolean,
    part: Float,
    colors: ArtColors,
) {
    if (avoided) line(colors.avoided, 4f, 30f, 88f, 72f, 88f, dashed = true)
    routeUpTo(way, 1f, colors)
    drawCircle(colors.accent, 7f, FAR_SIDE)
    val vehicleAt = way.getPosition(way.length * part)
    translate(THIEF_AT.x, THIEF_AT.y) {
        scale(THIEF_SIZE, pivot = Offset.Zero) { thief(lookingAt = vehicleAt - THIEF_AT + Offset(0f, 28f)) }
    }
    if (avoided) translate(33f, 88f) { scale(THIEF_SIZE, pivot = Offset.Zero) { noEntry(colors, Offset.Zero) } }
    vehicle(way, part, colors)
}

/** The map goes under a banner, an offer and a form to sign up. */
private fun DrawScope.coveredMap(
    lines: Lines,
    part: Float,
    colors: ArtColors,
) {
    follow(lines.decided, part * SWAP_AT, colors)
    risen(part, BANNER_AT) {
        panel(colors, Offset(6f, 6f), Size(88f, 20f))
        drawCircle(colors.avoided, 5f, Offset(17f, 16f))
        line(colors.ink, 3f, 28f, 13f, 74f, 13f)
        line(colors.faint, 3f, 28f, 19f, 60f, 19f)
    }
    risen(part, CARD_AT) {
        panel(colors, Offset(6f, 78f), Size(88f, 26f))
        drawRoundRect(colors.avoided, Offset(12f, 84f), Size(16f, 14f), CornerRadius(3f))
        line(colors.ink, 3f, 36f, 87f, 82f, 87f)
        line(colors.faint, 3f, 36f, 95f, 66f, 95f)
    }
    risen(part, FORM_AT) {
        panel(colors, Offset(20f, 30f), Size(60f, 44f))
        drawCircle(colors.ink, 5f, Offset(50f, 39f))
        for (y in floatArrayOf(48f, 56f)) drawRoundRect(colors.ink, Offset(28f, y), Size(44f, 5f), CornerRadius(2f), style = Stroke(1.5f))
        drawRoundRect(colors.avoided, Offset(34f, 65f), Size(32f, 6f), CornerRadius(3f))
    }
}

private fun DrawScope.panel(
    colors: ArtColors,
    at: Offset,
    size: Size,
) {
    drawRoundRect(colors.card, at, size, CornerRadius(5f))
    drawRoundRect(colors.ink, at, size, CornerRadius(5f), style = Stroke(1.5f))
}

/** What comes up from a little lower at [from], and stays. */
private fun DrawScope.risen(
    part: Float,
    from: Float,
    draw: DrawScope.() -> Unit,
) {
    if (part < from) return
    val left = 1f - between(part, from, from + COMES_UP)
    translate(0f, left * left * SIDE_HEIGHT / 4) { draw() }
}
