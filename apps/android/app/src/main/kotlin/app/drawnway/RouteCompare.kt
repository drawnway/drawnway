package app.drawnway

import app.drawnway.core.Point
import kotlin.math.IEEErem
import kotlin.math.abs

/** What is known of one route when two are compared. Null where it is not known. */
internal data class Measures(
    val seconds: Double? = null,
    val lengthMeters: Double? = null,
    /** Crossings and turns with no light. */
    val crossings: Int? = null,
    val tollPoints: Int? = null,
    val climbMeters: Double? = null,
)

private const val TIE_S = 60.0
private const val TIE_M = 100.0
private const val TIE_CLIMB_M = 10.0

internal enum class Measure(
    /** A difference no larger than this is none worth telling. */
    val tie: Double,
    val of: (Measures) -> Double?,
) {
    Time(TIE_S, { it.seconds }),
    Length(TIE_M, { it.lengthMeters }),
    Crossings(0.0, { it.crossings?.toDouble() }),
    Tolls(0.0, { it.tollPoints?.toDouble() }),
    Climb(TIE_CLIMB_M, { it.climbMeters }),
}

internal enum class Better { First, Second, Neither }

internal data class CompareRow(
    val measure: Measure,
    val first: Double?,
    val second: Double?,
    val better: Better,
)

/** For each measure the two values and the better one. Less is better in all of them. */
internal fun compareRows(
    first: Measures,
    second: Measures,
): List<CompareRow> =
    Measure.entries.map { measure ->
        val a = measure.of(first)
        val b = measure.of(second)
        CompareRow(measure, a, b, better(a, b, measure.tie))
    }

/** An unknown value is never beaten and never wins. */
private fun better(
    first: Double?,
    second: Double?,
    tie: Double,
): Better =
    when {
        first == null || second == null || abs(first - second) <= tie -> Better.Neither
        first < second -> Better.First
        else -> Better.Second
    }

private const val WHOLE_TURN = 360.0

/**
 * The line cut at [atMeters] as two lines to draw, both with the cut point. [along] is how far each
 * point of [line] is from the start.
 */
internal fun splitAt(
    line: List<Point>,
    along: List<Double>,
    atMeters: Double,
): Pair<List<Point>, List<Point>> {
    val after = along.indexOfFirst { it >= atMeters }
    if (after <= 0 || after >= line.size) return line to emptyList()
    val from = line[after - 1]
    val to = line[after]
    val span = along[after] - along[after - 1]
    val share = if (span > 0) (atMeters - along[after - 1]) / span else 0.0
    // The short way round, for a line over the 180th meridian.
    val east = (to.lng - from.lng).IEEErem(WHOLE_TURN)
    val cut = Point(from.lat + (to.lat - from.lat) * share, (from.lng + east * share).IEEErem(WHOLE_TURN))
    return (line.subList(0, after) + cut) to (listOf(cut) + line.subList(after, line.size))
}
