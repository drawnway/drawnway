package app.drawnway

import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point

/** A trip whose end was moved to a car park: the place it is for, and the car parks left to try. */
data class ParkingHunt(
    val place: PlacePin,
    /** The closest to the place first. */
    val lots: List<PlacePin>,
)

/** The car parks to try after [chosen], leaving out those known to be closed now. */
internal fun lotsAfter(
    chosen: Point,
    places: List<NearbyPlace>,
    openNow: Map<Point, Boolean>,
): List<PlacePin> =
    places
        .filter { it.position != chosen && openNow[it.position] != false }
        .map { PlacePin(it.position, it.name) }

/**
 * This plan ending at [lot], still for the place it was first for. A car park picked by hand
 * out of a new list keeps that place too: it is where the driver walks to.
 */
internal fun RoadPlan.parkingAt(
    lot: PlacePin,
    others: List<PlacePin>,
): RoadPlan? {
    val place = hunt?.place ?: destination ?: return null
    return copy(destination = lot, hunt = ParkingHunt(place, others), choosing = false, adding = false)
}

/** This plan ending at the next car park, or null when none is left. */
internal fun RoadPlan.nextLot(): RoadPlan? {
    val lots = hunt?.lots.orEmpty()
    return lots.firstOrNull()?.let { parkingAt(it, lots.drop(1)) }
}

/** What a route to [end] is called. A car park seldom has a name: the place the driver parks for tells the trip then. */
internal fun RoadPlan.nameTo(end: PlacePin): String = end.name ?: hunt?.place?.name ?: placeText(end.point)

/** Whether the end of the trip can be moved to a car park. A line drawn or brought in is never changed. */
internal fun UiState.canPark(): Boolean = canSkipStop() || (phase == Phase.Ready && planNow() != null && route?.reversed != true)
