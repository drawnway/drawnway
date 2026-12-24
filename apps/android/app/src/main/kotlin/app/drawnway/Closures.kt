package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** As many closures as one trip keeps. The service takes only a few places to keep off, and the newest are the ones ahead. */
private const val MOST_CLOSED = 8

/** The road closed at [place], which stays so until the trip ends. */
internal fun UiState.withClosed(place: Point): UiState = copy(closed = (closed + place).takeLast(MOST_CLOSED))

/** The closed roads as entries of the list of what is refused, with ids the kept ones never reach. */
internal fun closedEntries(closed: List<Point>): List<RefusedEntry> =
    closed.mapIndexed { index, place ->
        RefusedEntry(UInt.MAX_VALUE - index.toUInt(), name = null, enabled = true, place = RefusedPlace.Spot(place))
    }

/**
 * A road ahead the driver sees is closed. It is kept off for the rest of the trip. A calculated
 * route is asked for again around it. A line the driver brought stays as it is: the way back
 * to it, once they turn off, joins it past the closure.
 */
internal class Closures(
    private val state: MutableStateFlow<UiState>,
    /** On the main thread. */
    private val scope: CoroutineScope,
    /** Tells the core, which knows what is ahead. Null when there is no road ahead to speak of. */
    private val mark: suspend () -> Point?,
    /** The stops still ahead. */
    private val stopsLeft: () -> Int,
    /** Puts a new route under the trip, through that many stops. */
    private val reroute: suspend (Int) -> WayBackShown,
) {
    fun tell() {
        if (state.getAndUpdate { it.copy(closing = it.phase == Phase.Driving) }.closing) return
        scope.launch {
            try {
                around()
            } finally {
                state.update { it.copy(closing = false) }
            }
        }
    }

    private suspend fun around() {
        val place = mark()
        if (state.value.phase != Phase.Driving) return
        if (place == null) {
            state.update { it.copy(problem = Problem.NothingToClose, note = null) }
            return
        }
        val now = state.value.withClosed(place)
        state.update { it.withClosed(place).copy(problem = null, note = null) }
        if (now.route?.calculated != true) {
            state.update { it.copy(note = Note.ClosureKept) }
            return
        }
        val problem = reroute(stopsLeft()).problem
        state.update { if (it.phase == Phase.Driving) it.told(problem) else it }
    }
}

private fun UiState.told(problem: WayBackProblem?): UiState =
    when (problem) {
        null -> copy(note = Note.ClosureAround)
        WayBackProblem.NoWay -> copy(problem = Problem.NoWayAroundClosure)
        WayBackProblem.NoConnection, WayBackProblem.ServiceError -> copy(problem = Problem.RoadService)
    }
