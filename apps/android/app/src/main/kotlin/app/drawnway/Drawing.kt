package app.drawnway

import app.drawnway.core.Point

/** The most points of a drawn line: each leg can be a request to a service shared by everyone. */
internal const val MAX_DRAWN_POINTS = 100

/** How many changes can be taken back. */
private const val MAX_UNDO = 100

/** Enough points of a line to tell which way it starts. */
private const val ONTO_POINTS = 50

/** How the line goes from one point to the next. [id] tells a leg from the one that takes its place. */
internal sealed interface DrawnLeg {
    val id: Int

    /** Set by the driver: no change may touch the leg or its two ends. */
    val locked: Boolean get() = false

    data class Straight(
        override val id: Int,
        override val locked: Boolean = false,
        /** Straight only because the route service was not reached: there may be a road. */
        val unanswered: Boolean = false,
    ) : DrawnLeg

    /** To follow the roads, and not answered yet. */
    data class Waiting(
        override val id: Int,
    ) : DrawnLeg

    data class Road(
        override val id: Int,
        val line: List<Point>,
        override val locked: Boolean = false,
        /** How long it takes to drive, where the route service told. */
        val seconds: Double? = null,
    ) : DrawnLeg

    /** As the finger drew it, where the map has no road. */
    data class ByHand(
        override val id: Int,
        val line: List<Point>,
        override val locked: Boolean = false,
    ) : DrawnLeg
}

internal fun DrawnLeg.withLock(locked: Boolean): DrawnLeg =
    when (this) {
        is DrawnLeg.Waiting -> this
        is DrawnLeg.Straight -> copy(locked = locked)
        is DrawnLeg.Road -> copy(locked = locked)
        is DrawnLeg.ByHand -> copy(locked = locked)
    }

/** A point of the route. A [stop] is a place to halt at, any other only pulls the line its way. */
internal data class Spot(
    val at: Point,
    val name: String? = null,
    val stop: Boolean = false,
)

/** A round trip from [start]: how long it was asked to be and which way it leaves, in degrees. */
internal data class Loop(
    val start: Point,
    val meters: Double,
    val toward: Double,
)

/** The points of the driver and the leg between each two of them: one leg less than points. */
internal data class Trace(
    val spots: List<Spot> = emptyList(),
    val legs: List<DrawnLeg> = emptyList(),
) {
    val points: List<Point> by lazy { spots.map { it.at } }

    /**
     * A marked end that a longer route goes past is a stop on the way like the others, and can be one
     * too many. It is the one to lose its mark: the stops [before] stay.
     */
    fun withinStops(before: Trace): Trace {
        if (stopsOnTheWay <= MAX_STOPS) return this
        val stops = (1 until spots.lastIndex).filter { spots[it].stop }
        // The route can pass twice by the place of an end: the end is the one nearest to its side.
        val start = before.spots.firstOrNull()?.takeIf { it != spots.first() }
        val end = before.spots.lastOrNull()?.takeIf { it != spots.last() }
        val extra = stops.lastOrNull { spots[it] == end } ?: stops.firstOrNull { spots[it] == start } ?: stops.last()
        return copy(spots = spots.mapIndexed { at, spot -> if (at == extra) spot.copy(stop = false) else spot })
    }
}

/** A leg to ask the route service for. */
internal data class LegRequest(
    val id: Int,
    val from: Point,
    val to: Point,
    /** The first points of the line this leg leads onto, which it is to join the way that one runs. */
    val onto: List<Point> = emptyList(),
)

/**
 * A route being drawn. Every change gives a new value. A change makes new legs only where it
 * touches the line, so a leg already answered is never asked for or changed again.
 */
internal data class Drawing(
    val trace: Trace = Trace(),
    /** What [undo] goes back to, the last one first to return. */
    val past: List<Trace> = emptyList(),
    /** What [redo] goes back to, the last one first to return. */
    val future: List<Trace> = emptyList(),
    /** Whether the legs made from now on follow the roads. */
    val followRoads: Boolean = true,
    /** The point picked to be moved or removed. */
    val selected: Int? = null,
    /** The last leg asked for has no road, and is straight. */
    val roadMissed: Boolean = false,
    /** The round trip these points came from, while they are still as it made them. */
    val loop: Loop? = null,
    /** The name the route has in the library, when it is one of those being changed. */
    val name: String = "",
    val saveFailed: Boolean = false,
    /** The round trip last asked for could not be made. */
    val loopFailed: Boolean = false,
    /** Part of a recorded drive was not seen, and roads were put in its place. */
    val incomplete: Boolean = false,
    /** Whether the driver is being asked where they come into the route. */
    val asksStart: Boolean = false,
    /** The ways asked for to drive one of the legs. */
    val ways: LegWays? = null,
    /** Brought back after the app was closed under it. What was done before then cannot be undone any more. */
    val restored: Boolean = false,
    internal val nextLeg: Int = 0,
) {
    val canUndo: Boolean get() = past.isNotEmpty()

    /** Whether closing it loses something the driver did. */
    val losesWork: Boolean get() = canUndo || restored
    val canRedo: Boolean get() = future.isNotEmpty()
    val canAdd: Boolean get() = trace.points.size < MAX_DRAWN_POINTS
    val waiting: Boolean get() = trace.legs.any { it is DrawnLeg.Waiting }

    /** A leg is straight because the route service was not reached. */
    val unanswered: Boolean get() = trace.legs.any { it is DrawnLeg.Straight && it.unanswered && !it.locked }

    /** A stretch of a recorded drive nobody saw is crossed in a straight line, whatever stands there. */
    val gapIsStraight: Boolean get() = incomplete && trace.legs.any { it is DrawnLeg.Straight }

    fun add(point: Point): Drawing = add(Spot(point))

    fun add(spot: Spot): Drawing {
        if (!canAdd) return this
        val legs = if (trace.spots.isEmpty()) emptyList() else trace.legs + leg(0)
        return changed(Trace(trace.spots + spot, legs), made = 1, select = null)
    }

    /** Whether the point can be moved or removed: no leg that touches it is locked. */
    fun isFree(index: Int): Boolean =
        index in trace.spots.indices && listOf(index - 1, index).none { trace.legs.getOrNull(it)?.locked == true }

    fun move(
        index: Int,
        to: Point,
    ): Drawing {
        if (!isFree(index)) return this
        // The name was that of the place it stood at.
        val points = trace.spots.mapIndexed { at, spot -> if (at == index) spot.copy(at = to, name = null) else spot }
        // The leg that ends at the point and the one that starts there.
        val legs = trace.legs.mapIndexed { at, old -> if (at == index - 1 || at == index) leg(at - index + 1) else old }
        return changed(Trace(points, legs), made = 2, select = index)
    }

    fun remove(index: Int): Drawing {
        if (!isFree(index)) return this
        val points = trace.spots.filterIndexed { at, _ -> at != index }
        val legs =
            when (index) {
                0 -> trace.legs.drop(1)
                trace.spots.lastIndex -> trace.legs.dropLast(1)
                else -> trace.legs.take(index - 1) + leg(0) + trace.legs.drop(index + 1)
            }
        return changed(Trace(points, legs), made = 1, select = null)
    }

    fun undo(): Drawing {
        val before = past.lastOrNull() ?: return this
        return copy(trace = before, past = past.dropLast(1), future = future + trace, selected = null, roadMissed = false, loop = null)
    }

    fun redo(): Drawing {
        val after = future.lastOrNull() ?: return this
        return copy(trace = after, past = past + trace, future = future.dropLast(1), selected = null, roadMissed = false, loop = null)
    }

    fun select(index: Int?): Drawing = copy(selected = index?.takeIf { it in trace.points.indices })

    /** The point after the one selected, or before it, going round. The first or last with none. */
    fun selectNext(by: Int): Drawing {
        val count = trace.points.size
        if (count == 0) return this
        val from = selected ?: if (by > 0) -1 else count
        return copy(selected = (from + by).mod(count))
    }

    /** The first leg still to be answered. */
    fun pending(): LegRequest? {
        val index = trace.legs.indexOfFirst { it is DrawnLeg.Waiting }
        if (index < 0) return null
        val next = trace.legs.getOrNull(index + 1)
        val onto = if (next is DrawnLeg.ByHand || next?.locked == true) trace.legLine(index + 1).take(ONTO_POINTS) else emptyList()
        return LegRequest(trace.legs[index].id, trace.points[index], trace.points[index + 1], onto)
    }

    /**
     * Takes the answer for the leg [id]: its line, or null for a straight one. It is written
     * also where [undo] or [redo] would bring the leg back. A leg that is gone changes nothing.
     */
    fun solved(
        id: Int,
        line: List<Point>?,
        seconds: Double? = null,
        /** Nobody answered, so with no [line] nothing is known of the roads. */
        unanswered: Boolean = false,
    ): Drawing {
        val answer = if (line == null) DrawnLeg.Straight(id, unanswered = unanswered) else DrawnLeg.Road(id, line, seconds = seconds)
        val take = { old: Trace -> old.copy(legs = old.legs.map { if (it is DrawnLeg.Waiting && it.id == id) answer else it }) }
        val missed = line == null && !unanswered && trace.legs.any { it.id == id }
        return copy(trace = take(trace), past = past.map(take), future = future.map(take), roadMissed = roadMissed || missed)
    }

    /** Has the legs nobody answered for asked for again. A locked one stays as the driver left it. */
    fun askedAgain(): Drawing {
        val again = { old: Trace ->
            old.copy(legs = old.legs.map { if (it is DrawnLeg.Straight && it.unanswered && !it.locked) DrawnLeg.Waiting(it.id) else it })
        }
        return if (unanswered) copy(trace = again(trace), past = past.map(again), future = future.map(again)) else this
    }

    internal fun leg(offset: Int): DrawnLeg = if (followRoads) DrawnLeg.Waiting(nextLeg + offset) else DrawnLeg.Straight(nextLeg + offset)

    internal fun changed(
        next: Trace,
        made: Int,
        select: Int?,
    ): Drawing =
        copy(
            trace = next.withinStops(trace),
            past = (past + trace).takeLast(MAX_UNDO),
            future = emptyList(),
            nextLeg = nextLeg + made,
            selected = select,
            roadMissed = false,
            loop = null,
            saveFailed = false,
            loopFailed = false,
        )
}
