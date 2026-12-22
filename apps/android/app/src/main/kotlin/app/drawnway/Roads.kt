package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.foundPlaces
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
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
}
