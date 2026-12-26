package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.NotePass
import app.drawnway.core.Point
import app.drawnway.core.RehearsalStop
import app.drawnway.core.RouteHeights
import app.drawnway.core.RouteNote
import app.drawnway.core.Tolls
import app.drawnway.core.Track
import app.drawnway.core.routeOfTracks
import app.drawnway.core.withRouteNote
import app.drawnway.core.withoutRouteNote
import app.drawnway.voice.NoteVoices
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "RouteExtras"

/** A correction takes seconds to come, so a second one during one change is already unlikely. */
private const val FIXED_TRIES = 3

/** Whether the driver is still where they were at [before]: same phase, same route, nothing newly asked. */
private fun UiState.isWhere(before: UiState): Boolean {
    val sameRoute = before.route?.isStill(route) ?: (route == null)
    return sameRoute && phase == before.phase && place == before.place && tracks == null
}

/** A file that holds several lines, waiting for the driver to say which one to follow. */
class TrackQuestion(
    val tracks: List<Track>,
    internal val bytes: ByteArray,
)

/** The hard junctions of a route, looked at one by one before leaving. */
data class Rehearsal(
    /** The loading of the route they belong to. */
    val load: ULong,
    val stops: List<RehearsalStop>,
    val index: Int = 0,
) {
    val current: RehearsalStop? get() = stops.getOrNull(index)

    /** One more or one less, or null past either end. */
    internal fun moved(by: Int): Rehearsal? = copy(index = index + by).takeIf { it.current != null }
}

/** The rehearsal of the route on screen, before the trip. */
internal fun UiState.rehearsing(): Rehearsal? = rehearsal?.takeIf { phase == Phase.Ready && it.load == route?.load }

/** What the screen can ask about the line of a route beside driving it. */
class LineActions(
    /** Opens the line at an index of a file with several, or all of them joined with null. */
    val openTrack: (Int?) -> Unit = {},
    /** Keeps every line as a route of its own. One with no name takes that of the list, in the order of the file. */
    val openEachTrack: (List<String>) -> Unit = {},
    val dropTracks: () -> Unit = {},
    /** The driver has seen how many routes were brought in. */
    val broughtSeen: () -> Unit = {},
    /** Writes a note at a place of the open route, with how far along it is when that is known. */
    val addNote: (Point, String, Double?) -> Unit = { _, _, _ -> },
    /** The same with what was just recorded, which is heard in place of the text. */
    val addVoiceNote: (Point, String, Double?) -> Unit = { _, _, _ -> },
    /** Records a note and plays it. Null where there is nothing to record with. */
    val noteVoices: NoteVoices? = null,
    val removeNote: (RouteNote) -> Unit = {},
    val rehearse: () -> Unit = {},
    /** Moves the rehearsal by so many junctions. Past its end it is over. */
    val rehearseNext: (Int) -> Unit = {},
    val endRehearsal: () -> Unit = {},
    /** How the line climbs. Null when the service gives no answer. */
    val heights: suspend (List<Point>) -> RouteHeights? = { null },
    /** The range of an electric car on the line. */
    val charge: ChargeActions = ChargeActions(),
    /** The tolls of the line, asked for at a tap. Null when the service gives no answer. */
    val tolls: suspend (List<Point>) -> Tolls? = { null },
    val weather: RouteWeather = RouteWeather(),
)

/** Changes a file, told whether it runs against the route as it is shown. Null when there is nothing to change. */
private typealias FileChange = (ByteArray, Boolean) -> ByteArray?

private fun pass(
    alongM: Double?,
    backwards: Boolean,
): NotePass? = alongM?.let { NotePass(it, backwards) }

/** The parts of a route file beside its line, and a look at its junctions. Used from the main thread. */
internal class RouteExtras(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val shelf: RouteShelf,
    private val open: (RouteSource) -> Boolean,
    private val compute: CoroutineDispatcher,
    private val heights: suspend (List<Point>) -> RouteHeights?,
    private val charge: ChargeActions,
    private val tolls: suspend (List<Point>) -> Tolls?,
    private val openEachTrack: (List<String>) -> Unit,
    private val weather: RouteWeather,
    private val noteVoices: NoteVoices,
    /** The junctions of the route of a loading, read where the core lives. */
    private val junctions: suspend (ULong) -> List<RehearsalStop>,
) {
    private val changes = Mutex()

    val actions =
        LineActions(
            openTrack = ::openTrack,
            openEachTrack = openEachTrack,
            dropTracks = { state.update { it.copy(tracks = null) } },
            broughtSeen = { state.update { it.copy(brought = null) } },
            addNote = { at, text, alongM -> rewrite { file, back -> withRouteNote(file.direct(), at, text, pass(alongM, back), null) } },
            addVoiceNote = ::addVoiceNote,
            noteVoices = noteVoices,
            removeNote = { note -> rewrite { file, back -> withoutRouteNote(file.direct(), note.point, note.text, pass(note.atM, back)) } },
            rehearse = ::rehearse,
            heights = heights,
            charge = charge,
            tolls = tolls,
            weather = weather,
            rehearseNext = { by -> state.update { it.copy(rehearsal = it.rehearsal?.moved(by)) } },
            endRehearsal = { state.update { it.copy(rehearsal = null) } },
        )

    private fun addVoiceNote(
        at: Point,
        text: String,
        alongM: Double?,
    ) {
        val asked = state.value
        scope.launch {
            // With no sound the text is still worth keeping.
            val sound = noteVoices.recording()
            noteVoices.forget()
            if (state.value.isWhere(asked)) {
                rewrite { file, back -> withRouteNote(file.direct(), at, text, pass(alongM, back), sound) }
            }
        }
    }

    private fun openTrack(index: Int?) {
        val question = state.value.tracks ?: return
        state.update { it.copy(tracks = null) }
        val asked = state.value
        scope.launch {
            val file = changed { routeOfTracks(question.bytes.direct(), index?.toUInt()) }
            // The driver went on to something else meanwhile, and that stays.
            if (state.value.isWhere(asked)) {
                val opened = file != null && open(RouteSource.Fetched(file))
                if (!opened) state.update { it.copy(problem = Problem.BadFile) }
            }
        }
    }

    /** Changes the file of the open route and opens it again. Its line keeps every point. */
    private fun rewrite(change: FileChange) {
        val route = state.value.route ?: return
        val id = route.id ?: return
        scope.launch {
            // One change at a time: two at once would both start from the same file, and one would be lost.
            val kept = changes.withLock { rewriteFiles(id, route.reversed, change) }
            // The driver may have opened another route or started by now, or turned to another version of this one.
            val shown = state.value.route?.takeIf { it.id == id && state.value.phase == Phase.Ready }
            if (!kept) {
                state.update { it.copy(problem = Problem.RouteNotKept) }
            } else if (shown != null) {
                open(RouteSource.Saved(id, shown.reversed, shown.corrected))
            }
        }
    }

    /** The corrected versions are files of their own, and have the same notes. */
    private suspend fun rewriteFiles(
        id: String,
        shownBack: Boolean,
        change: FileChange,
    ): Boolean {
        val bytes = shelf.bytes(id)?.let { changed { change(it, shownBack) } } ?: return false
        // Each corrected version runs the way it is driven, and not the way of the file.
        return shelf.rewrite(id, bytes) &&
            changeFixed(id, false) { change(it, shownBack) } &&
            changeFixed(id, true) { change(it, !shownBack) }
    }

    /** Changes a corrected version, when there is one. One kept while it was being changed is read and changed instead. */
    private suspend fun changeFixed(
        id: String,
        reversed: Boolean,
        change: (ByteArray) -> ByteArray?,
    ): Boolean {
        repeat(FIXED_TRIES) {
            val was = shelf.fixed(id, reversed) ?: return true
            val now = changed { change(was) } ?: return true
            val swapped = shelf.swapFixed(id, reversed, was, now) ?: return false
            if (swapped) return true
        }
        return false
    }

    private suspend fun changed(change: () -> ByteArray?): ByteArray? =
        withContext(compute) {
            try {
                change()
            } catch (e: CoreException) {
                Log.w(TAG, "A route file was not changed (${e.javaClass.simpleName})")
                null
            }
        }

    private fun rehearse() {
        val load = state.value.route?.load ?: return
        scope.launch {
            val stops =
                try {
                    junctions(load)
                } catch (_: CoreException) {
                    // Another route was opened meanwhile.
                    return@launch
                }
            state.update { it.copy(rehearsal = Rehearsal(load, stops)) }
        }
    }
}
