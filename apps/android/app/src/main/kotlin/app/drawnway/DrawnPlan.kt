package app.drawnway

import app.drawnway.core.PlanLeg
import app.drawnway.core.PlanLegKind
import app.drawnway.core.PlanPoint
import app.drawnway.core.PlannedRoute
import app.drawnway.core.Point

/** What the core writes into the route file, so the drawing can be opened and changed again. */
internal fun Trace.toPlan(name: String): PlannedRoute =
    PlannedRoute(
        name = name,
        points = spots.map { PlanPoint(it.at, it.name, it.stop) },
        legs =
            legs.mapIndexed { index, leg ->
                val kind =
                    when (leg) {
                        is DrawnLeg.Road -> PlanLegKind.ROAD
                        is DrawnLeg.ByHand -> PlanLegKind.BY_HAND
                        is DrawnLeg.Straight, is DrawnLeg.Waiting -> PlanLegKind.STRAIGHT
                    }
                PlanLeg(kind, leg.locked, legLine(index), (leg as? DrawnLeg.Road)?.seconds)
            },
    )

/** The drawing a planned route was saved from. Every leg keeps its line: none is asked for again. */
internal fun PlannedRoute.toDrawing(): Drawing {
    val drawn =
        legs.mapIndexed { index, leg ->
            when (leg.kind) {
                PlanLegKind.ROAD -> DrawnLeg.Road(index, leg.line, leg.locked, leg.timeS)
                PlanLegKind.BY_HAND -> DrawnLeg.ByHand(index, leg.line, leg.locked)
                PlanLegKind.STRAIGHT -> DrawnLeg.Straight(index, leg.locked)
            }
        }
    return Drawing(trace = Trace(points.map { Spot(it.point, it.name, it.stop) }, drawn), nextLeg = drawn.size)
}

/**
 * A route someone else drew, to go on from. Its line is one locked leg, so it stays as it came
 * until the driver frees it. Null for a line too short to be one.
 */
internal fun drawingOn(line: List<Point>): Drawing? {
    if (line.size < 2) return null
    val leg = DrawnLeg.ByHand(0, line, locked = true)
    return Drawing(trace = Trace(listOf(Spot(line.first()), Spot(line.last())), listOf(leg)), nextLeg = 1)
}
