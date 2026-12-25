package app.drawnway

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface StreetProblem {
    data object NotOnStreet : StreetProblem

    /** The part could not be asked for. It can be asked again. */
    data object Unreachable : StreetProblem

    data class NoNumber(
        val number: UInt,
    ) : StreetProblem
}

/** A street picked from the search, or a stretch marked on the map, while the driver says how much to avoid. */
internal data class StreetPick(
    /** Null for a stretch marked on the map, of whatever road is there. */
    val found: FoundPlace?,
    /** The name the entry gets, when it is known. */
    val name: String? = found?.name,
    val partial: Boolean = found == null,
    /** Null until the part is chosen and the map service has answered. */
    val street: StreetPlaces? = null,
    val marks: StretchMarks = StretchMarks(),
    val oneWay: Boolean = false,
    /** The part between the marks, drawn before it is saved. */
    val part: RefusedPlace.Street? = null,
    val problem: StreetProblem? = null,
    val busy: Boolean = false,
    /** What the map is to show: where the street is and, after house numbers were typed, both ends of the part. */
    val look: List<Point> = listOfNotNull(found?.point),
) {
    val canSave: Boolean get() = !busy && (!partial || part != null)
}

private const val MAX_STREET_TEXT = 100

/** The search for a street to avoid. Kept while a street found is looked at, so that Back returns to the others. */
internal class StreetSearch(
    scope: CoroutineScope,
    private val streets: RefusedStreets,
) {
    private val lookup = PlaceLookup(scope)

    var text by mutableStateOf("")
        private set
    val found: PlaceSearch? get() = lookup.found
    val searching: Boolean get() = lookup.searching
    val ready: Boolean get() = !searching && text.isNotBlank()

    fun write(typed: String) {
        text = typed.take(MAX_STREET_TEXT)
        lookup.clear()
    }

    fun look() {
        val wanted = text
        if (ready) lookup.look { streets.find(wanted) }
    }
}

/** The state of adding one street. One question at a time: a new one drops the one before. Main thread. */
internal class StreetPicker(
    private val scope: CoroutineScope,
    private val streets: RefusedStreets,
    /** False when the list did not take it. */
    private val add: (RefusedPlace, String?) -> Boolean,
    private val done: () -> Unit,
) {
    private val _pick = MutableStateFlow<StreetPick?>(null)
    val pick = _pick.asStateFlow()
    private var job: Job? = null

    fun open(found: FoundPlace) {
        job?.cancel()
        _pick.value = StreetPick(found)
    }

    /** A stretch of any road, marked on the map. With [from], it starts there. */
    fun openRoad(
        from: Point?,
        name: String?,
    ) {
        job?.cancel()
        _pick.value =
            StreetPick(found = null, name = name, street = streets.road, marks = StretchMarks(from), look = listOfNotNull(from))
    }

    fun close() {
        job?.cancel()
        _pick.value = null
    }

    fun choose(partial: Boolean) {
        job?.cancel()
        _pick.update { it?.copy(partial = partial, busy = false, problem = null) }
        val now = _pick.value ?: return
        if (partial && now.street == null) {
            now.found?.let(::lookUp)
        } else if (partial) {
            measure()
        }
    }

    /** Marks an end of the part. [name] is that of the road there, when the map shows it. */
    fun tap(
        at: Point,
        name: String? = null,
    ) {
        val now = _pick.value ?: return
        if (!now.partial || now.street == null) return
        val marks = now.marks.tap(at)
        // A stretch started again may be of another road.
        val known = if (now.found == null && marks.to == null) name else now.name ?: name
        // The answer to the marks before would be saved as the part between these.
        job?.cancel()
        _pick.value = now.copy(marks = marks, name = known, part = null, problem = null, busy = false)
        measure()
    }

    /** The name of the road the marked stretch follows, or none. */
    fun follows(name: String?) = _pick.update { if (it?.found == null) it?.copy(name = name) else it }

    /** Asks for the part once more, after nobody answered. */
    fun again() {
        _pick.update { it?.copy(problem = null) }
        measure()
    }

    fun oneWay(on: Boolean) {
        _pick.update { it?.copy(oneWay = on, part = null, problem = null) }
        measure()
    }

    fun numbers(
        from: UInt,
        to: UInt,
    ) {
        val street = _pick.value?.street ?: return
        job?.cancel()
        _pick.update { it?.copy(busy = true, part = null, problem = null) }
        job =
            scope.launch {
                val start = street.at(from)
                val end = street.at(to)
                if (start == null || end == null) {
                    val missing = if (start == null) from else to
                    _pick.update { it?.copy(busy = false, marks = StretchMarks(), problem = StreetProblem.NoNumber(missing)) }
                } else {
                    _pick.update { it?.copy(busy = false, marks = StretchMarks(start, end), look = listOf(start, end)) }
                    measure()
                }
            }
    }

    fun save() {
        val now = _pick.value?.takeIf { it.canSave } ?: return
        if (now.partial) {
            now.part?.let { if (add(it, now.name)) done() }
            return
        }
        val found = now.found ?: return
        _pick.value = now.copy(busy = true)
        job =
            scope.launch {
                val place = RefusedPlace.Street(points = streets.whole(found), stretch = null, oneWay = false)
                if (add(place, found.name)) done() else _pick.update { it?.copy(busy = false) }
            }
    }

    private fun lookUp(found: FoundPlace) {
        _pick.update { it?.copy(busy = true) }
        job =
            scope.launch {
                val answer = streets.map(found)
                _pick.update { it?.copy(street = answer, busy = false) }
            }
    }

    /** Takes the part between the two marks, once both are set. */
    private fun measure() {
        val now = _pick.value ?: return
        val street = now.street ?: return
        val from = now.marks.from ?: return
        val to = now.marks.to ?: return
        job?.cancel()
        _pick.value = now.copy(busy = true)
        job =
            scope.launch {
                val answer = street.part(from, to, now.oneWay)
                val problem =
                    when (answer) {
                        is StreetPart.Found -> null
                        StreetPart.NotOneStreet -> StreetProblem.NotOnStreet
                        StreetPart.Unreachable -> StreetProblem.Unreachable
                    }
                _pick.update { it?.copy(busy = false, part = (answer as? StreetPart.Found)?.place, problem = problem) }
            }
    }
}
