package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.StreetStretch
import app.drawnway.core.streetsAtEnds
import app.drawnway.core.streetsThatHold

/** The streets avoided whole that one of [places] can be on. */
internal fun List<RefusedEntry>.thatHold(places: List<Point>): List<RefusedEntry> =
    if (isEmpty()) this else streetsThatHold(this, places).map { this[it.toInt()] }

/**
 * The avoided streets where a stop or the destination is: those a route still ends on after
 * being asked to stay off them, by the names of its roads, and the parts [places] are right on.
 */
internal fun List<RefusedEntry>.streetsAtEnds(
    along: List<StreetStretch>,
    places: List<Point>,
): List<Entered> {
    if (isEmpty()) return emptyList()
    // The line of each is only to be drawn.
    val named = along.map { it.copy(line = emptyList()) }
    return streetsAtEnds(this, named, places).map { this[it.toInt()] }.map { Entered(ProblemKind.REFUSED_STREET, it.name, it.id) }
}

/** The state after the driver let the route end on what they avoid, for this trip only. */
internal fun UiState.endsAllowed(): UiState = copy(lifted = lifted + endsOn.mapNotNull { it.refused }, endsOn = emptyList())

/** The state after the driver kept to the list. They are not asked again on this trip. */
internal fun UiState.endsKept(): UiState = copy(endsKept = endsKept + endsOn.mapNotNull { it.refused }, endsOn = emptyList())

/** The state with what the answer [ends] on, without what the driver has answered for. */
internal fun UiState.withEnds(ends: List<Entered>): UiState = copy(endsOn = ends.filter { it.refused != null && it.refused !in endsKept })
