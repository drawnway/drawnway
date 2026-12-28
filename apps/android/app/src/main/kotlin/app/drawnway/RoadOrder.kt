package app.drawnway

import app.drawnway.core.Point

/** From this many stops on, their order is worth asking the route service about. */
internal const val STOPS_TO_ORDER = 2

/** The stops in the [order] the route service found best, or null when it is not an order of them. */
internal fun inOrder(
    stops: List<PlacePin>,
    order: List<Int>,
): List<PlacePin>? {
    if (order.size != stops.size || order.toSet().size != stops.size) return null
    return order.map { stops.getOrNull(it) ?: return null }
}

/**
 * The plan the stops are changed in: the one being put together or, for a road route opened
 * again from the library, the one read from its file.
 */
internal fun UiState.planNow(): RoadPlan? {
    if (plan.destination != null) return plan
    return route?.takeIf { it.calculated }?.let { planUnderWay(plan, it) }
}

/**
 * What to ask for to choose another way to the same place. Null when no place is known, as with a route brought in, and
 * for a route that was not kept, which could not be given back.
 */
internal fun UiState.planToChooseAgain(): RoadPlan? =
    planNow()?.takeIf { phase == Phase.Ready && route?.id != null && it.destination != null }

/** With nothing being planned. A trip keeps its plan: a new route for it is asked for with what it stays off. */
internal fun UiState.withoutPlan(): UiState = if (phase == Phase.Driving) this else copy(plan = RoadPlan(), findingRoad = false)

/** Whether back, from looking for a stop, is to the routes being chosen among. With a route put aside for it, back is to that route. */
internal fun RoadPlan.goesBackToChoices(): Boolean {
    val chose = choices.size > 1 || blocked.isNotEmpty()
    return chose && (again || (asideId == null && stops.isEmpty()))
}

/**
 * The stops to number on the map, in the order they are driven: those of the road route being
 * put together or, for any other route, those its file has on its line.
 */
internal fun UiState.stopsOnMap(): List<Point> = (planNow()?.stops ?: route?.stops.orEmpty()).map { it.point }
