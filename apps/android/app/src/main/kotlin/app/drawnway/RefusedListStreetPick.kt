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

    data class NoNumber(
        val number: UInt,
    ) : StreetProblem
}

/** A street picked from the search, while the driver says how much of it to avoid. */
internal data class StreetPick(
    val found: FoundPlace,
    val partial: Boolean = false,
    /** Null until the part is chosen and the map service has answered. */
    val lookup: StreetLookup? = null,
    val marks: StretchMarks = StretchMarks(),
    val oneWay: Boolean = false,
    /** The part between the marks, drawn before it is saved. */
    val part: RefusedPlace.Street? = null,
    val problem: StreetProblem? = null,
    val busy: Boolean = false,
    /** What the map is to show after house numbers were typed: both ends of the part. */
    val look: List<Point> = emptyList(),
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

    fun close() {
        job?.cancel()
        _pick.value = null
    }

    fun choose(partial: Boolean) {
        job?.cancel()
        _pick.update { it?.copy(partial = partial, busy = false, problem = null) }
        val now = _pick.value ?: return
        if (partial && now.lookup !is StreetLookup.Found) {
            lookUp(now.found)
        } else if (partial) {
            measure()
        }
    }

    fun tap(at: Point) {
        val now = _pick.value ?: return
        if (!now.partial || now.lookup !is StreetLookup.Found) return
        _pick.value = now.copy(marks = now.marks.tap(at), part = null, problem = null)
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
        val street = (_pick.value?.lookup as? StreetLookup.Found)?.street ?: return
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
            now.part?.let { if (add(it, now.found.name)) done() }
            return
        }
        _pick.value = now.copy(busy = true)
        job =
            scope.launch {
                val place = RefusedPlace.Street(points = streets.whole(now.found), stretch = null, oneWay = false)
                if (add(place, now.found.name)) done() else _pick.update { it?.copy(busy = false) }
            }
    }

    private fun lookUp(found: FoundPlace) {
        _pick.update { it?.copy(lookup = null, busy = true) }
        job =
            scope.launch {
                val answer = streets.map(found)
                _pick.update { it?.copy(lookup = answer, busy = false) }
            }
    }

    /** Takes the part between the two marks, once both are set. */
    private fun measure() {
        val now = _pick.value ?: return
        val street = (now.lookup as? StreetLookup.Found)?.street ?: return
        val from = now.marks.from ?: return
        val to = now.marks.to ?: return
        job?.cancel()
        _pick.value = now.copy(busy = true)
        job =
            scope.launch {
                val part = street.part(from, to, now.oneWay)
                val problem = StreetProblem.NotOnStreet.takeIf { part == null }
                _pick.update { it?.copy(busy = false, part = part, problem = problem) }
            }
    }
}
