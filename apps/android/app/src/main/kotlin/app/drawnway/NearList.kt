package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace

/** Nearer the line than this, a refused place can change what a route is asked about. */
private const val MATTERS_M = 1_000.0

/**
 * What is written down of a list reaches further than what is compared: the corrected line and
 * the one as drawn are not the same, and a place near one of them must be known to the other.
 */
private const val WRITTEN_M = 5_000.0

/** An entry without its name: another name changes nothing on the line. */
private fun RefusedEntry.mark(): Int = (id to place).toString().hashCode()

private fun List<RefusedEntry>.marked(): Map<Int, RefusedEntry> = filter { it.enabled }.associateBy { it.mark() }

/** The entries within [withinM] of [line], and the areas it runs in. */
internal fun List<RefusedEntry>.near(
    line: List<Point>,
    withinM: Double = MATTERS_M,
): List<RefusedEntry> = filter { it.place.isNear(line, withinM) }

private fun RefusedPlace.isNear(
    line: List<Point>,
    withinM: Double,
): Boolean {
    // One point is a line of no length, which nothing would be near of.
    val way = if (line.size == 1) line + line else line
    val side = points()
    val closed = if (this is RefusedPlace.Area) side + side.take(1) else side
    // The side of an area can pass by with both its corners far.
    return side.any { nearestOnLine(way, it, withinM) != null } ||
        way.any { nearestOnLine(closed, it, withinM) != null } ||
        (this is RefusedPlace.Area && way.any { it.isInside(side) })
}

/** Counts the sides crossed on the way east: an odd number is inside. */
private fun Point.isInside(corners: List<Point>): Boolean =
    corners.indices.count { i ->
        val a = corners[i]
        val b = corners[(i + 1) % corners.size]
        (a.lat > lat) != (b.lat > lat) && lng < (b.lng - a.lng) * (lat - a.lat) / (b.lat - a.lat) + a.lng
    } % 2 == 1

/** The list a corrected line was made for, as kept beside it, so that a restart can tell an old one. */
internal fun listMark(
    refused: List<RefusedEntry>,
    line: List<Point>,
): String =
    refused
        .near(line, WRITTEN_M)
        .marked()
        .keys
        .sorted()
        .joinToString(" ")

/** Whether the list of [mark] and [refused] ask the same of [line]. A change far from it is none. */
internal fun isListOf(
    mark: String,
    refused: List<RefusedEntry>,
    line: List<Point>,
): Boolean {
    val then = mark.split(' ').mapNotNull { it.toIntOrNull() }.toSet()
    val now = refused.marked()
    return now.keys.containsAll(then) &&
        (now - then)
            .values
            .toList()
            .near(line)
            .isEmpty()
}

/** Whether both lists ask the same of [line]. A change far from it is none. */
internal fun List<RefusedEntry>.isSameListAs(
    other: List<RefusedEntry>,
    line: List<Point>,
): Boolean {
    if (this == other) return true
    val one = marked()
    val two = other.marked()
    return ((one - two.keys).values + (two - one.keys).values).near(line).isEmpty()
}
