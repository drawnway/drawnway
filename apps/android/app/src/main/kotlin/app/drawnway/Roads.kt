package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.foundPlaces
import app.drawnway.core.roadRouteAsGpx
import app.drawnway.core.roadRouteRequest
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What a search for a place came to. */
sealed interface PlaceSearch {
    class Found(
        val places: List<FoundPlace>,
    ) : PlaceSearch

    class Failed(
        val problem: RoadProblem,
    ) : PlaceSearch
}

/**
 * Places found by what they are called, and the way to one of them along the roads. The road
 * route is kept like a route from a file, so it is followed the same way and opens again
 * with no network.
 */
internal class Roads(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    /** Where the search is ranked around: what the map shows. */
    private val near: () -> Point?,
    /** Where the driver is now, asked when a route needs its start. */
    private val here: suspend () -> Point?,
    private val open: (RouteSource) -> Boolean,
) {
    suspend fun find(text: String): PlaceSearch {
        val answer = service.places(text.trim(), near(), state.value.languageTag())
        val bytes = answer.bytes ?: return PlaceSearch.Failed(answer.problem ?: RoadProblem.Nothing)
        return try {
            PlaceSearch.Found(foundPlaces(bytes.direct()))
        } catch (_: CoreException) {
            PlaceSearch.Failed(RoadProblem.Nothing)
        }
    }

    /** Asks for the road route from where the driver is to [place] and opens it. */
    fun routeTo(place: PlacePin) {
        if (state.value.phase != Phase.Idle) return
        state.update { it.copy(findingRoad = true, problem = null) }
        scope.launch {
            val problem = fetch(place)
            state.update { it.copy(findingRoad = false, problem = problem ?: it.problem) }
        }
    }

    private suspend fun fetch(place: PlacePin): Problem? {
        val from = here() ?: return Problem.NoLocation
        val request = requestFor(from, place.point) ?: return Problem.NoRoad
        val answer = service.route(request)
        val bytes = answer.bytes ?: return if (answer.problem == RoadProblem.Nothing) Problem.NoRoad else Problem.RoadService
        val gpx =
            try {
                roadRouteAsGpx(bytes.direct(), place.name ?: placeText(place.point))
            } catch (_: CoreException) {
                return Problem.NoRoad
            }
        return if (open(RouteSource.Fetched(gpx))) null else Problem.Other
    }

    /** What to ask the route service, with the driver's choices. Null for a point off the Earth. */
    private fun requestFor(
        from: Point,
        to: Point,
    ): String? =
        try {
            roadRouteRequest(from, to, state.value.preferences.routeOptions)
        } catch (_: CoreException) {
            null
        }
}
