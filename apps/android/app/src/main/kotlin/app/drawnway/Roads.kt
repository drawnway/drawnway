package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.foundPlaces
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import app.drawnway.region.PlaceFinder
import kotlinx.coroutines.flow.MutableStateFlow

/** What a search for a place came to. */
sealed interface PlaceSearch {
    class Found(
        val places: List<FoundPlace>,
    ) : PlaceSearch

    class Failed(
        val problem: RoadProblem,
    ) : PlaceSearch
}

/** Places found by what they are called. */
internal class Roads(
    private val state: MutableStateFlow<UiState>,
    private val service: RoadService,
    /** Where the search is ranked around: what the map shows. */
    private val near: () -> Point?,
    /** Searches the regions kept on the device, for when the service cannot be reached. */
    private val finder: PlaceFinder,
) {
    /** The nearest to [here] come first. It stays on the device: the service is told only the region. */
    suspend fun find(
        text: String,
        here: Point?,
    ): PlaceSearch {
        val answer = service.places(text.trim(), near(), state.value.languageTag())
        val bytes = answer.bytes ?: return onDevice(text, here, answer.problem ?: RoadProblem.Nothing)
        return try {
            PlaceSearch.Found(foundPlaces(bytes.direct(), here))
        } catch (_: CoreException) {
            PlaceSearch.Failed(RoadProblem.Nothing)
        }
    }

    /** What the regions kept on the device have by that name. Costs no request, so it can follow the typing. */
    suspend fun findKept(
        text: String,
        here: Point?,
    ): List<FoundPlace> = finder.find(text, here ?: near(), here)

    private suspend fun onDevice(
        text: String,
        here: Point?,
        problem: RoadProblem,
    ): PlaceSearch {
        val found = findKept(text, here)
        return if (found.isEmpty()) PlaceSearch.Failed(problem) else PlaceSearch.Found(found)
    }

    /** What stands at a place, as the map has it. Asked only where the driver allows lookups. */
    suspend fun addressOf(place: Point): String? {
        if (!state.value.preferences.onlineLookups) return null
        val bytes = service.placeAt(place, state.value.languageTag()).bytes ?: return null
        return try {
            foundPlaces(bytes.direct(), null).firstOrNull()?.let { found ->
                listOf(found.name, found.detail).filter(String::isNotBlank).joinToString(", ")
            }
        } catch (_: CoreException) {
            null
        }
    }
}
