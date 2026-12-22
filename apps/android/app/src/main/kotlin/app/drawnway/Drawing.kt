package app.drawnway

import app.drawnway.core.Point

/** The most points of a drawn line: each leg can be a request to a service shared by everyone. */
internal const val MAX_DRAWN_POINTS = 100

/** How many changes can be taken back. */
private const val MAX_UNDO = 100

/** How the line goes from one point to the next. [id] tells a leg from the one that takes its place. */
internal sealed interface DrawnLeg {
    val id: Int

    data class Straight(
        override val id: Int,
    ) : DrawnLeg

    /** To follow the roads, and not answered yet. */
    data class Waiting(
        override val id: Int,
    ) : DrawnLeg

    data class Road(
        override val id: Int,
        val line: List<Point>,
    ) : DrawnLeg
}

/** The points the driver tapped and the leg between each two of them: one leg less than points. */
internal data class Trace(
    val points: List<Point> = emptyList(),
    val legs: List<DrawnLeg> = emptyList(),
)

/** A leg to ask the route service for. */
internal data class LegRequest(
    val id: Int,
    val from: Point,
    val to: Point,
)

/**
 * A route being drawn. Every change gives a new value. A change makes new legs only where it
 * touches the line, so a leg already answered is never asked for or changed again.
 */
internal data class Drawing(
    val trace: Trace = Trace(),
    /** What [undo] goes back to, the last one first to return. */
    val past: List<Trace> = emptyList(),
    /** Whether the legs made from now on follow the roads. */
    val followRoads: Boolean = true,
    /** The point picked to be moved or removed. */
    val selected: Int? = null,
    /** The last leg asked for has no road, and is straight. */
    val roadMissed: Boolean = false,
    private val nextLeg: Int = 0,
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canAdd: Boolean get() = trace.points.size < MAX_DRAWN_POINTS
    val waiting: Boolean get() = trace.legs.any { it is DrawnLeg.Waiting }

    fun add(point: Point): Drawing {
        if (!canAdd) return this
        val legs = if (trace.points.isEmpty()) emptyList() else trace.legs + leg(0)
        return changed(Trace(trace.points + point, legs), made = 1, select = null)
    }

    fun move(
        index: Int,
        to: Point,
    ): Drawing {
        if (index !in trace.points.indices) return this
        val points = trace.points.mapIndexed { at, point -> if (at == index) to else point }
        // The leg that ends at the point and the one that starts there.
        val legs = trace.legs.mapIndexed { at, old -> if (at == index - 1 || at == index) leg(at - index + 1) else old }
        return changed(Trace(points, legs), made = 2, select = index)
    }

    fun remove(index: Int): Drawing {
        if (index !in trace.points.indices) return this
        val points = trace.points.filterIndexed { at, _ -> at != index }
        val legs =
            when (index) {
                0 -> trace.legs.drop(1)
                trace.points.lastIndex -> trace.legs.dropLast(1)
                else -> trace.legs.take(index - 1) + leg(0) + trace.legs.drop(index + 1)
            }
        return changed(Trace(points, legs), made = 1, select = null)
    }

    fun undo(): Drawing {
        val before = past.lastOrNull() ?: return this
        return copy(trace = before, past = past.dropLast(1), selected = null, roadMissed = false)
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
        return LegRequest(trace.legs[index].id, trace.points[index], trace.points[index + 1])
    }

    /**
     * Takes the answer for the leg [id]: its line, or null for a straight one. It is written
     * also where [undo] would bring the leg back. A leg that is gone changes nothing.
     */
    fun solved(
        id: Int,
        line: List<Point>?,
    ): Drawing {
        val answer = if (line == null) DrawnLeg.Straight(id) else DrawnLeg.Road(id, line)
        val take = { old: Trace -> old.copy(legs = old.legs.map { if (it is DrawnLeg.Waiting && it.id == id) answer else it }) }
        val missed = line == null && trace.legs.any { it.id == id }
        return copy(trace = take(trace), past = past.map(take), roadMissed = roadMissed || missed)
    }

    private fun leg(offset: Int): DrawnLeg = if (followRoads) DrawnLeg.Waiting(nextLeg + offset) else DrawnLeg.Straight(nextLeg + offset)

    private fun changed(
        next: Trace,
        made: Int,
        select: Int?,
    ): Drawing =
        copy(
            trace = next,
            past = (past + trace).takeLast(MAX_UNDO),
            nextLeg = nextLeg + made,
            selected = select,
            roadMissed = false,
        )
}
