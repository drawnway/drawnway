package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RouteJoin
import app.drawnway.core.routeJoin

/** Closer than this to its start, a route needs no way there. */
private const val AT_START_M = 300.0

/** Whether a driver at [here] has a way to go before the route starts. Not known without a position. */
internal fun LoadedRoute.startsAwayFrom(here: Point?): Boolean {
    // A calculated route already leaves from the driver.
    val asItCame = id != null && !calculated
    val start = line.firstOrNull()?.takeIf { asItCame && toPlace == null } ?: return false
    return here == null || metersBetween(here, start) > AT_START_M
}

/** Where a driver at [from] comes into the route when not at its start. Null when that is its start or its end. */
internal fun Trace.joinFrom(from: Point): RouteJoin? =
    try {
        routeJoin(legs.indices.map(::legLine), from)
    } catch (_: CoreException) {
        null
    }

/**
 * The route with the way by road from [start] put before it: to its first point, or to the
 * place where it is joined. What is kept of its line is locked, so it stays as it came.
 */
internal fun Drawing.joined(
    start: Spot,
    join: RouteJoin?,
): Drawing {
    val rest = if (join == null) trace else trace.from(join)
    if (rest.spots.isEmpty()) return copy(asksStart = false)
    val kept = rest.copy(legs = rest.legs.map { it.withLock(true) })
    val whole =
        if (kept.spots.first().at == start.at) {
            // Already on the line: there is no way to it.
            if (join == null) null else kept
        } else {
            kept.withRoom()?.let { Trace(listOf(start) + it.spots, listOf(DrawnLeg.Waiting(nextLeg)) + it.legs) }
        }
    return (whole?.let { changed(it, made = 1, select = null) } ?: this).copy(asksStart = false)
}

/** The same line driven from its end to its start. How long its legs take the other way is not known. */
internal fun Drawing.turnedRound(): Drawing = copy(trace = Trace(trace.spots.reversed(), trace.legs.reversed().map(DrawnLeg::turnedRound)))

private fun DrawnLeg.turnedRound(): DrawnLeg =
    when (this) {
        is DrawnLeg.Road -> copy(line = line.reversed(), seconds = null)
        is DrawnLeg.ByHand -> copy(line = line.reversed())
        is DrawnLeg.Straight, is DrawnLeg.Waiting -> this
    }

/** The same line with room for one more point: with none, two legs become one. Null when every point is a stop. */
private fun Trace.withRoom(): Trace? {
    if (spots.size < MAX_DRAWN_POINTS) return this
    val at = (1 until spots.lastIndex).firstOrNull { !spots[it].stop } ?: return null
    val one = DrawnLeg.ByHand(legs[at].id, legLine(at - 1) + legLine(at).drop(1), locked = true)
    return Trace(spots.filterIndexed { index, _ -> index != at }, legs.take(at - 1) + one + legs.drop(at + 1))
}

private fun Trace.from(join: RouteJoin): Trace {
    val index = join.leg.toInt()
    val first =
        when (val old = legs[index]) {
            is DrawnLeg.Road -> old.copy(line = join.rest)
            is DrawnLeg.ByHand -> old.copy(line = join.rest)
            is DrawnLeg.Straight, is DrawnLeg.Waiting -> old
        }
    return Trace(listOf(Spot(join.rest.first())) + spots.drop(index + 1), listOf(first) + legs.drop(index + 1))
}
