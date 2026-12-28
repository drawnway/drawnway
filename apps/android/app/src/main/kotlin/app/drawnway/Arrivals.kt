package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.arrivalPoint
import app.drawnway.core.arrivalRequest
import app.drawnway.nav.RoadService
import app.drawnway.nav.roadsAround
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "Arrivals"

/** Somebody waits for the route, which serves without this too. */
private const val ARRIVAL_LIMIT_MS = 3_500L
private const val PLACES_KEPT = 64

/** The end of a route further than this from the place was led somewhere else. */
private const val SAME_END_M = 400.0

/** What the map told of the entrance of a place: [at] is null when the place itself is as good. */
internal class Entrance(
    val at: Point?,
)

/**
 * Where a car enters the places the driver goes to: a shop is known by the middle of its building,
 * and the road nearest to that may be the street behind. Asked while the place is looked at, so
 * that the route seldom waits for it.
 *
 * Used from the main thread only.
 */
internal class Arrivals(
    private val state: StateFlow<UiState>,
    /** Null when nothing was learned, so it is asked again another time. */
    private val ask: suspend (Point) -> Entrance?,
) {
    private val known = LinkedHashMap<Point, Entrance>()
    private val asking = Mutex()

    /** Where the routes to a destination went first. Those asked for beside them end there too, whatever is learned meanwhile. */
    private var settled: Pair<PlacePin, Point>? = null

    /** Asks about each place looked at, before a route to it is wanted. */
    suspend fun follow() {
        state.map { now -> now.place.takeIf { now.phase == Phase.Idle } }.distinctUntilChanged().collectLatest { place ->
            if (place != null) {
                settled = null
                learn(place)
            }
        }
    }

    /** A route is wanted anew. What could not be learned for the one before is asked for again. */
    fun startOver() {
        settled = null
    }

    /** Where the routes of [plan] go: its stops, then its destination. */
    suspend fun of(plan: RoadPlan): List<Point> {
        val end = plan.destination?.let { endOf(it) }
        return plan.stops.map { entranceOf(it) ?: it.point } + listOfNotNull(end)
    }

    private suspend fun endOf(destination: PlacePin): Point {
        settled?.let { (place, end) -> if (place == destination) return end }
        val now = state.value
        // Under way the trip goes on to where it was going, with nothing asked and nobody waiting.
        val goesOn = now.phase == Phase.Driving && now.planNow()?.destination == destination
        if (!goesOn) learn(destination)
        val before = if (goesOn) now.endNear(destination.point) else null
        return (entranceOf(destination) ?: before ?: destination.point).also { settled = destination to it }
    }

    private fun entranceOf(place: PlacePin): Point? = known[place.point]?.at?.takeIf { place.hasEntrance }

    private suspend fun learn(place: PlacePin) {
        if (!place.hasEntrance || !state.value.preferences.onlineLookups || place.point in known) return
        withTimeoutOrNull(ARRIVAL_LIMIT_MS) {
            asking.withLock {
                val told = if (place.point in known) null else ask(place.point)
                if (told != null) keep(place.point, told)
            }
        }
    }

    private fun keep(
        place: Point,
        entrance: Entrance,
    ) {
        if (known.size >= PLACES_KEPT) {
            // The stops of the trip end where they did, however many places are looked at meanwhile.
            val inUse =
                state.value
                    .planNow()
                    ?.run { stops + listOfNotNull(destination) }
                    .orEmpty()
                    .mapTo(HashSet()) { it.point }
            known.keys.firstOrNull { it !in inUse }?.let(known::remove)
        }
        known[place] = entrance
    }
}

/** A point pressed on the map is meant as it is, and one worked out is not the one of a building. */
private val PlacePin.hasEntrance: Boolean get() = name != null && !approximate

/** Where the calculated route under the trip ends, when that is at [place]: all there is to tell it for one opened again. */
private fun UiState.endNear(place: Point): Point? =
    route
        ?.takeIf { it.calculated }
        ?.line
        ?.lastOrNull()
        ?.takeIf { metersApart(it, place) <= SAME_END_M }

/** Reads the entrance from what the place search knows of the place and the router of the roads around it. */
internal fun entranceAsker(
    service: RoadService,
    compute: CoroutineDispatcher,
): suspend (Point) -> Entrance? =
    { place ->
        try {
            service.placeAt(place, languageTag = "").bytes?.let { about ->
                val request = withContext(compute) { arrivalRequest(about.direct(), place) }
                if (request == null) {
                    Entrance(null)
                } else {
                    service.roadsAround(request).bytes?.let { roads ->
                        withContext(compute) { Entrance(arrivalPoint(about.direct(), roads.direct(), place)) }
                    }
                }
            }
        } catch (e: CoreException) {
            // The class only: the message can hold the place asked about.
            Log.i(TAG, "The entrance of a place cannot be read (${e.javaClass.simpleName})")
            null
        }
    }
