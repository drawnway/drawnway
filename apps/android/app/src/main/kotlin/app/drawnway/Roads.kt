package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.PlaceRanking
import app.drawnway.core.Point
import app.drawnway.core.foundPlaces
import app.drawnway.core.otherSpelling
import app.drawnway.core.rankedPlaces
import app.drawnway.core.typedAddress
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import app.drawnway.region.PlaceFinder
import app.drawnway.region.ReadyRegions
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
    /** Where the search is ranked around when nobody knows where the driver is: what the map shows. */
    private val near: () -> Point?,
    /** Searches the regions kept on the device, for when the service cannot be reached. */
    private val finder: PlaceFinder,
    private val houses: HouseNumbers,
) {
    /** The nearest to [here] come first. The service is told only roughly where that is. */
    suspend fun find(
        text: String,
        here: Point?,
    ): PlaceSearch {
        val around = here ?: near()
        val answer = service.places(text.trim(), around, state.value.languageTag())
        val bytes = answer.bytes ?: return onDevice(text, here, answer.problem ?: RoadProblem.Nothing)
        return try {
            val found = best(text, bytes, around, here)
            PlaceSearch.Found(if (found.allSaid) found.places else onStreet(text, around, here) ?: found.places)
        } catch (_: CoreException) {
            PlaceSearch.Failed(RoadProblem.Nothing)
        }
    }

    private suspend fun best(
        text: String,
        bytes: ByteArray,
        around: Point?,
        here: Point?,
    ): PlaceRanking {
        val typed = ranked(text, bytes, around, here)
        return if (typed.allSaid) typed else corrected(text, around, here) ?: typed
    }

    /**
     * The address in [text] on the street it names, or null when it has no number or there is no such street. For a
     * house the map does not have the service gives the same number on other streets, or the street with no number.
     */
    private suspend fun onStreet(
        text: String,
        around: Point?,
        here: Point?,
    ): List<FoundPlace>? {
        val typed = typedAddress(text) ?: return null
        val bytes = service.places(typed.street, around, state.value.languageTag()).bytes ?: return null
        val streets = orNull { best(typed.street, bytes, around, here) }?.places.orEmpty().filter(FoundPlace::isStreet)
        return houses.on(streets, typed.number).map { it.copy(awayM = here?.awayFrom(it)) }.ifEmpty { null }
    }

    private fun Point.awayFrom(place: FoundPlace): Double = metersApart(this, place.point)

    /**
     * What is found with each slip in the text put right, or null when that is no better. The
     * service takes a word only as the map has it, so nothing with every word may be a slip in one.
     */
    private suspend fun corrected(
        text: String,
        around: Point?,
        here: Point?,
    ): PlaceRanking? {
        val meant = finder.corrected(text) ?: return null
        val bytes = service.places(meant, around, state.value.languageTag()).bytes ?: return null
        return orNull { ranked(meant, bytes, around, here) }?.takeIf(PlaceRanking::allSaid)
    }

    /** Asked in both spellings of a name that has two: Luis is Luiz as often as not. */
    private suspend fun ranked(
        text: String,
        bytes: ByteArray,
        around: Point?,
        here: Point?,
    ): PlaceRanking {
        val other = otherSpelling(text)?.let { service.places(it, around, state.value.languageTag()).bytes }
        return other?.let { orNull { rankedPlaces(listOf(bytes, it), text, around, here) } }
            ?: rankedPlaces(listOf(bytes), text, around, here)
    }

    /** An answer asked for beside the first one, when it cannot be read, takes nothing from it. */
    private inline fun orNull(read: () -> PlaceRanking): PlaceRanking? =
        try {
            read()
        } catch (_: CoreException) {
            null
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
            foundPlaces(bytes.direct()).firstOrNull()?.let { found ->
                listOf(found.name, found.detail).filter(String::isNotBlank).joinToString(", ")
            }
        } catch (_: CoreException) {
            null
        }
    }
}

internal fun roadsByName(
    state: MutableStateFlow<UiState>,
    service: RoadService,
    regions: ReadyRegions,
    dispatchers: DriveDispatchers,
    near: () -> Point?,
): Roads {
    val finder = PlaceFinder(regions, dispatchers.io)
    return Roads(state, service, near, finder, HouseNumbers(service, dispatchers.compute, finder::house))
}
