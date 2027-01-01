package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.spotsToAvoid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** As many closures as one trip keeps. The service takes only a few places to keep off, and the newest are the ones ahead. */
private const val MOST_CLOSED = 8

/** With no way out before the place marked, it is tried this much further on: about a city block. */
private const val FURTHER_M = 100.0
private const val TRIES = 3

/** The road closed at [place], which stays so until the trip ends. */
internal fun UiState.withClosed(place: Point): UiState = copy(closed = (closed + place).takeLast(MOST_CLOSED))

/** The closed roads as entries of the list of what is refused, with ids the kept ones never reach. */
internal fun closedEntries(closed: List<Point>): List<RefusedEntry> =
    closed.mapIndexed { index, place ->
        RefusedEntry(UInt.MAX_VALUE - index.toUInt(), name = null, enabled = true, place = RefusedPlace.Spot(place))
    }

/**
 * The spots a route along [way] keeps off. A road closed ahead is close to the vehicle, where
 * what is always avoided is let through: it goes in with those of the plan, [avoided], which are
 * never dropped.
 */
internal fun UiState.spotsOff(
    avoided: List<Point>,
    way: List<Point>,
): List<Point> = spotsToAvoid(closed.asReversed() + avoided, refusedNow().spots().map { it.point }, way)

/** The closed roads of a trip as the text they are kept in, and back. A part that is no place is left out. */
internal fun encodeClosed(closed: List<Point>): String = closed.joinToString(";", transform = ::encodeTripPlace)

internal fun decodeClosed(text: String?): List<Point> = text.orEmpty().split(';').mapNotNull { decodeTripPlace(it, null)?.point }

/** Whether this is one of [closedEntries]. */
internal fun Entered.isClosure(): Boolean = refused != null && refused > UInt.MAX_VALUE - MOST_CLOSED.toUInt()

/** Whether the route that would be taken still runs through a closed road, which is no way around it. */
internal fun PlanAnswer.Routes.entersClosure(): Boolean = entered.firstOrNull().orEmpty().any(Entered::isClosure)

/**
 * A road ahead the driver sees is closed. It is kept off for the rest of the trip. A calculated
 * route is asked for again around it. A line the driver brought stays as it is: the way back
 * to it, once they turn off, joins it past the closure.
 */
internal class Closures(
    private val state: MutableStateFlow<UiState>,
    /** On the main thread. */
    private val scope: CoroutineScope,
    /** Tells the core, which knows what is ahead, that much further on. Null when there is no road ahead to speak of. */
    private val mark: suspend (Double) -> Point?,
    /** The stops still ahead. */
    private val stopsLeft: () -> Int,
    /** Writes the closed roads on the trip, for one taken up again after the app was closed under it. */
    private val keep: (List<Point>) -> Unit = {},
    /** Puts a new route under the trip, through that many stops. One that still enters the closed road is no way. */
    private val reroute: suspend (Int) -> WayBackShown,
) {
    fun tell() {
        if (state.getAndUpdate { it.copy(closing = it.phase == Phase.Driving) }.closing) return
        scope.launch {
            val asking = launch { around() }
            // The trip may end before the answer comes, and the next one has closures of its own.
            val over =
                launch {
                    state.first { it.phase != Phase.Driving }
                    asking.cancel()
                }
            try {
                asking.join()
            } finally {
                over.cancel()
                state.update { it.copy(closing = false) }
            }
        }
    }

    /** Kept at once, for the trip to keep off it still should the system close the app. */
    private fun keepOff(
        place: Point,
        before: List<Point>,
    ) {
        state.update { if (it.phase == Phase.Driving) it.copy(closed = before).withClosed(place) else it }
        val now = state.value
        // A demo is not the trip that waits to be taken up again.
        if (now.phase == Phase.Driving && !now.demo) keep(now.closed)
    }

    private suspend fun around() {
        val before = state.value.closed
        val place = mark(0.0)
        if (state.value.phase != Phase.Driving) return
        if (place == null) {
            state.update { it.copy(problem = Problem.NothingToClose, note = null) }
            return
        }
        keepOff(place, before)
        state.update { it.copy(problem = null, note = null) }
        if (state.value.route?.calculated != true) {
            state.update { it.copy(note = Note.ClosureKept) }
            return
        }
        var problem = askAround()
        var tries = 1
        // The vehicle and the place can be on one block, which has no other way out of it.
        while (problem == WayBackProblem.NoWay && tries < TRIES && state.value.phase == Phase.Driving) {
            val further = mark(FURTHER_M * tries++) ?: break
            keepOff(further, before)
            problem = askAround()
        }
        if (problem != null) keepOff(place, before)
        state.update { if (it.phase == Phase.Driving) it.told(problem) else it }
    }

    private suspend fun askAround(): WayBackProblem? = reroute(stopsLeft()).problem
}

private fun UiState.told(problem: WayBackProblem?): UiState =
    when (problem) {
        null -> copy(note = Note.ClosureAround)
        WayBackProblem.NoWay -> copy(problem = Problem.NoWayAroundClosure)
        WayBackProblem.NoConnection, WayBackProblem.ServiceError -> copy(problem = Problem.RoadService)
    }
