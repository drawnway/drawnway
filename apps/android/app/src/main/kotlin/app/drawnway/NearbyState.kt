package app.drawnway

import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.ParkingKind
import app.drawnway.core.Point

/** What a list of places is of. */
enum class NearbyTarget(
    val kind: NearbyKind,
) {
    Fuel(NearbyKind.FUEL),
    Charging(NearbyKind.CHARGING),
    Parking(NearbyKind.PARKING),
    Food(NearbyKind.FOOD),

    /** The car parks at the end of the route, not those along it. */
    Destination(NearbyKind.PARKING),
}

/** The lists of places beside the route: what is open, what it holds and what was picked. */
data class NearbyState(
    /** The route all of this is about. A list of another route is never shown. */
    val route: LoadedRoute? = null,
    val open: Boolean = false,
    /** Null while the categories are offered. */
    val target: NearbyTarget? = null,
    val places: List<NearbyPlace> = emptyList(),
    val asking: Boolean = false,
    val failed: Boolean = false,
    /** The place picked from the list, shown on the map. */
    val focus: NearbyPlace? = null,
    /** Whether the places whose hours were understood are open. The others have no entry. */
    val openNow: Map<Point, Boolean> = emptyMap(),
) {
    /** This, when it is about [shown], and nothing otherwise. */
    fun of(shown: LoadedRoute?): NearbyState = if (route != null && route.isStill(shown)) this else NearbyState()
}

/**
 * Where a route leads: the place a trip heads straight for, or the end of a calculated road
 * route. A line the driver drew leads nowhere in particular, nor does a road route turned round.
 */
internal fun LoadedRoute.destination(): Point? = toPlace ?: line.lastOrNull().takeIf { calculated }

/**
 * What the map shows closely while parking is looked for at the end of a route: that end first, then its car parks or
 * the one picked. The whole route would leave them in a heap. Empty when nothing of it is looked for, and in a trip.
 */
internal fun UiState.parkingArea(): List<Point> {
    val shown = nearby.of(route)
    // The look at the junctions has the map and the panel to itself.
    if (phase != Phase.Ready || rehearsing() != null || shown.target != NearbyTarget.Destination) return emptyList()
    val end = plan.hunt?.place?.point ?: route?.destination() ?: return emptyList()
    val lots = shown.focus?.let(::listOf) ?: shown.places
    return (listOf(end) + lots.map { it.position }).distinct()
}

/**
 * Whether the list of places is in the panel, with the map free to be moved and brought closer. Before a trip only: during
 * one the panel is that of the trip.
 */
internal fun UiState.listsPlaces(): Boolean =
    phase == Phase.Ready && rehearsing() == null && nearby.of(route).let { it.open && it.target != null }

/** Whether the map is for the places looked for alone, clear of what is offered over it. */
internal fun UiState.showsPlacesAlone(): Boolean = listsPlaces() || parkingArea().isNotEmpty()

/** Whether parking is offered at the end of the route. Not during the look at the junctions, which has the map. */
internal fun UiState.offersParking(): Boolean = preferences.offerParking && route?.destination() != null && rehearsing() == null

/** Whether a hint would be out of place: with no internet that is told instead, and a car park picked is all the panel is about. */
internal fun UiState.keepsHintsBack(online: Boolean): Boolean = (phase == Phase.Idle && !online) || listsPlaces() || pickedParking() != null

/** The car park picked for the end of a route not yet started. The panel tells of it, and the map stays clear. */
internal fun UiState.pickedParking(): NearbyPlace? = nearby.of(route).focus?.takeIf { parkingArea().isNotEmpty() }

/** Who looks for parking on the way to a place wants it there: car parks along the way are of no use then. */
internal fun NearbyTarget.on(route: LoadedRoute?): NearbyTarget =
    if (this == NearbyTarget.Parking && route?.destination() != null) NearbyTarget.Destination else this

/** What a row says of a place under its name. */
internal sealed interface NearbyDetail {
    data class Off(
        val meters: Double,
    ) : NearbyDetail

    data class Fee(
        val paid: Boolean,
    ) : NearbyDetail

    data class Built(
        val kind: ParkingKind,
    ) : NearbyDetail

    data class Capacity(
        val cars: Int,
    ) : NearbyDetail

    data class Hours(
        val open: Boolean,
    ) : NearbyDetail
}

/** Along the route a row says how far off it the place is; at the destination, what parking there is like. */
internal fun NearbyPlace.details(
    target: NearbyTarget,
    /** Whether it is open now. Null when its hours are not known. */
    open: Boolean? = null,
): List<NearbyDetail> {
    val hours = listOfNotNull(open?.let(NearbyDetail::Hours))
    return if (target != NearbyTarget.Destination) {
        hours + NearbyDetail.Off(offM)
    } else {
        hours +
            listOfNotNull(
                fee?.let(NearbyDetail::Fee),
                parking?.let(NearbyDetail::Built),
                capacity?.let { NearbyDetail.Capacity(it.toInt()) },
            )
    }
}
