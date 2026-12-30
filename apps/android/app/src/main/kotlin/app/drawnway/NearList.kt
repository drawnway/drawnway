package app.drawnway

import app.drawnway.core.NearFor
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.refusedNear

/** An entry without its name: another name changes nothing on the line. */
private fun RefusedEntry.mark(): Int = (id to place).toString().hashCode()

private fun List<RefusedEntry>.marked(): Map<Int, RefusedEntry> = filter { it.enabled }.associateBy { it.mark() }

/** The entries that matter for [line], and the areas it runs in. */
internal fun List<RefusedEntry>.near(
    line: List<Point>,
    whatFor: NearFor = NearFor.COMPARING,
): List<RefusedEntry> = if (isEmpty()) this else refusedNear(map { it.place }, line, whatFor).map { this[it.toInt()] }

/** The list a corrected line was made for, as kept beside it, so that a restart can tell an old one. */
internal fun listMark(
    refused: List<RefusedEntry>,
    line: List<Point>,
): String =
    refused
        .near(line, NearFor.WRITING)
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
