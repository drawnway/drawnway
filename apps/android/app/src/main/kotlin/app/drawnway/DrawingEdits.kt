package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.roundTripPoints

/** The core announces this many stops on the way. The two ends are not counted. */
internal val Trace.canStopMore: Boolean get() = stopsOnTheWay < MAX_STOPS

internal val Trace.stopsOnTheWay: Int get() = spots.drop(1).dropLast(1).count { it.stop }

/** Puts a point on the leg at [index], to pull the line at that place. The two halves are new legs. */
internal fun Drawing.insert(
    index: Int,
    at: Point,
): Drawing {
    val old = trace.legs.getOrNull(index) ?: return this
    if (old.locked || !canAdd) return this
    val spots = trace.spots.take(index + 1) + Spot(at) + trace.spots.drop(index + 1)
    val legs = trace.legs.take(index) + leg(0) + leg(1) + trace.legs.drop(index + 1)
    return changed(Trace(spots, legs), made = 2, select = index + 1)
}

/** Goes on from the last point along the [line] a finger drew. With no point yet the line starts the route. */
internal fun Drawing.addByHand(line: List<Point>): Drawing {
    val start = trace.spots.lastOrNull() ?: line.firstOrNull()?.let(::Spot) ?: return this
    val way = (listOf(start.at) + line).zipWithNext().mapNotNull { (from, to) -> to.takeIf { it != from } }
    val room = MAX_DRAWN_POINTS - trace.spots.size
    if (way.isEmpty() || room < (if (trace.spots.isEmpty()) 2 else 1)) return this
    val before = trace.spots.ifEmpty { listOf(start) }
    val leg = DrawnLeg.ByHand(nextLeg, listOf(start.at) + way)
    return changed(Trace(before + Spot(way.last()), trace.legs + leg), made = 1, select = null)
}

/** Locks the leg at [index], or frees it. A leg still waiting for its road has nothing to keep yet. */
internal fun Drawing.toggleLock(index: Int): Drawing {
    val old = trace.legs.getOrNull(index)
    if (old == null || old is DrawnLeg.Waiting) return this
    val legs = trace.legs.mapIndexed { at, leg -> if (at == index) leg.withLock(!leg.locked) else leg }
    return changed(trace.copy(legs = legs), made = 0, select = selected)
}

/** Makes the point a place to halt at, or only a point to pass. */
internal fun Drawing.toggleStop(index: Int): Drawing {
    val spot = trace.spots.getOrNull(index) ?: return this
    if (!spot.stop && !trace.canStopMore) return this
    val spots = trace.spots.mapIndexed { at, old -> if (at == index) old.copy(stop = !old.stop) else old }
    return changed(trace.copy(spots = spots), made = 0, select = selected)
}

/** Whether the points can change places: no leg is locked, and there is an order to choose. */
internal val Drawing.canReorder: Boolean get() = trace.spots.size > 2 && trace.legs.none { it.locked }

/**
 * The points in another [order], given by their positions. A leg that still joins the same two
 * points the same way is kept as it is. An order that is not one of these points changes nothing.
 */
internal fun Drawing.reordered(order: List<Int>): Drawing {
    val whole = order.size == trace.spots.size && order.toSet() == trace.spots.indices.toSet()
    if (!canReorder || !whole || order == trace.spots.indices.toList()) return this
    return relaid(order.map(trace.spots::get), order)
}

/** The point at [index] moved [by] places in the list. */
internal fun Drawing.shifted(
    index: Int,
    by: Int,
): Drawing {
    val to = index + by
    if (index !in trace.spots.indices || to !in trace.spots.indices) return this
    return reordered(
        trace.spots.indices
            .toMutableList()
            .apply { add(to, removeAt(index)) },
    ).select(to)
}

/** Whether the route ends where it starts. */
internal val Trace.closed: Boolean get() = spots.size > 1 && spots.last().at == spots.first().at

/** The route goes back to where it starts. With [oneStep] one undo takes back the change before it too. */
internal fun Drawing.returned(oneStep: Boolean = false): Drawing {
    val start = trace.spots.firstOrNull() ?: return this
    if (trace.spots.size < 2 || trace.closed || !canAdd) return this
    val back = add(start)
    return if (oneStep) back.copy(past = past) else back
}

/** Draws the round trip, or says on the drawing that it cannot be made. */
internal fun Drawing.goRound(
    loop: Loop,
    points: (Loop) -> List<Point> = { roundTripPoints(it.start, it.meters, it.toward) },
): Drawing {
    val made =
        try {
            round(loop, points(loop))
        } catch (_: CoreException) {
            this
        }
    return if (made === this) copy(loopFailed = true) else made
}

/** The round trip [loop] in the place of what was drawn, through [points] and back to its start. */
internal fun Drawing.round(
    loop: Loop,
    points: List<Point>,
): Drawing {
    val spots = (listOf(loop.start) + points + loop.start).map(::Spot)
    if (spots.size > MAX_DRAWN_POINTS || trace.legs.any { it.locked }) return this
    val legs = List(spots.size - 1) { leg(it) }
    return changed(Trace(spots, legs), made = legs.size, select = null).copy(loop = loop)
}

/** A place to stop at: right after the point selected when there is a leg to put it on, and at the end otherwise. */
internal fun Drawing.addStop(
    at: Point,
    name: String?,
): Drawing {
    val spot = Spot(at, name, stop = trace.canStopMore)
    // A locked leg takes no point: the place goes to the end.
    val leg = selected?.takeIf { trace.legs.getOrNull(it)?.locked == false } ?: return add(spot)
    val inserted = insert(leg, at)
    if (inserted === this) return this
    val spots = inserted.trace.spots.mapIndexed { index, old -> if (index == leg + 1) spot else old }
    return inserted.copy(trace = inserted.trace.copy(spots = spots))
}

private fun Drawing.relaid(
    spots: List<Spot>,
    order: List<Int>,
): Drawing {
    val legs = order.zipWithNext().mapIndexed { at, (from, to) -> if (to == from + 1) trace.legs[from] else leg(at) }
    return changed(Trace(spots, legs), made = legs.size, select = null)
}
