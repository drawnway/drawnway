package app.drawnway

import app.drawnway.core.Point
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val EARTH_RADIUS_M = 6_371_008.8
private const val HALF_CIRCLE_DEG = 180.0

/** The whole line of a drawing. A leg still waiting for its road is shown straight. */
internal fun Trace.line(): List<Point> {
    if (points.size < 2) return points
    val line = ArrayList<Point>()
    for (index in legs.indices) {
        // Where one leg ends the next begins: the point is written once.
        for (point in legLine(index)) if (line.lastOrNull() != point) line.add(point)
    }
    return line
}

/** The line of one leg, both ends included. */
internal fun Trace.legLine(index: Int): List<Point> =
    when (val leg = legs[index]) {
        is DrawnLeg.Road -> leg.line
        is DrawnLeg.ByHand -> leg.line
        is DrawnLeg.Straight, is DrawnLeg.Waiting -> listOf(points[index], points[index + 1])
    }

internal fun lengthMeters(line: List<Point>): Double = line.zipWithNext(::metersApart).sum()

/** The great circle distance, which needs no case for the line where east meets west. */
internal fun metersApart(
    from: Point,
    to: Point,
): Double {
    val radians = PI / HALF_CIRCLE_DEG
    val north = sin((to.lat - from.lat) * radians / 2)
    val east = sin((to.lng - from.lng) * radians / 2)
    val half = north * north + cos(from.lat * radians) * cos(to.lat * radians) * east * east
    return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(half)))
}

/**
 * The line as a GPX track called [name], so it is kept and followed like any file brought in.
 * It carries no mark of a road route: it is a drawn line, and no other way takes its place.
 */
internal fun drawnGpx(
    name: String,
    line: List<Point>,
): ByteArray =
    buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<gpx version="1.1" creator="Drawnway" xmlns="http://www.topografix.com/GPX/1/1">""")
        append("<trk><name>").append(xmlText(name)).append("</name><trkseg>\n")
        for (point in line) {
            appendLine(String.format(Locale.ROOT, """<trkpt lat="%.7f" lon="%.7f"/>""", point.lat, point.lng))
        }
        append("</trkseg></trk>\n</gpx>\n")
    }.toByteArray()

/** [text] as XML can hold it: what has a meaning is escaped, what it cannot hold is left out. */
private fun xmlText(text: String): String =
    buildString {
        for (character in text) {
            when (character) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\uFFFE', '\uFFFF' -> Unit
                else -> if (!character.isISOControl()) append(character)
            }
        }
    }
