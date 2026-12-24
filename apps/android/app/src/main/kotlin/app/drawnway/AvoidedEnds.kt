package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.StreetStretch

/** A place this close to the part of a street that is avoided is on it. */
private const val ON_PART_M = 25.0

/** The stretches of a street are told by a point each, so a place on it can be this far from the nearest. */
private const val NEAR_STREET_M = 1_000.0

/** A road of the same name this close is the same street, which can be kept as a single point. */
private const val SAME_TOWN_M = 20_000.0

/** Whether one of [places] can be on this street, all of which is avoided. */
internal fun RefusedEntry.passesNear(
    places: List<Point>,
    within: Double = NEAR_STREET_M,
): Boolean {
    val street = place as? RefusedPlace.Street ?: return false
    return enabled && street.stretch == null && street.points.any { at -> places.any { metersBetween(at, it) <= within } }
}

/**
 * The avoided streets where a stop or the destination is: those a route still ends on after
 * being asked to stay off them, by the names of its roads, and the parts [places] are right on.
 */
internal fun List<RefusedEntry>.streetsAtEnds(
    along: List<StreetStretch>,
    places: List<Point>,
): List<Entered> {
    val names = along.filter { it.ends }.map { it.street }.toSet()
    return filter { entry ->
        val street = entry.place as? RefusedPlace.Street
        val part = street?.stretch
        when {
            street == null || !entry.enabled -> false

            // Another town can have a street of that name.
            part == null -> entry.name in names && entry.passesNear(places, SAME_TOWN_M)

            else -> places.any { nearestOnLine(part, it, ON_PART_M) != null }
        }
    }.map { Entered(ProblemKind.REFUSED_STREET, it.name, it.id) }
}

/** The state after the driver let the route end on what they avoid, for this trip only. */
internal fun UiState.endsAllowed(): UiState = copy(lifted = lifted + endsOn.mapNotNull { it.refused }, endsOn = emptyList())

/** The state after the driver kept to the list. They are not asked again on this trip. */
internal fun UiState.endsKept(): UiState = copy(endsKept = endsKept + endsOn.mapNotNull { it.refused }, endsOn = emptyList())

/** The state with what the answer [ends] on, without what the driver has answered for. */
internal fun UiState.withEnds(ends: List<Entered>): UiState = copy(endsOn = ends.filter { it.refused != null && it.refused !in endsKept })
