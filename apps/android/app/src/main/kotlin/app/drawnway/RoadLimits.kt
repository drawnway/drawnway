package app.drawnway

import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "RoadLimits"
private const val SUFFIX = ".limits"
private const val BACK = "-back"
private const val FIXED = "-fixed"

/** Each line of a route has its own file: its two directions, and the corrected version of each. */
private fun limitsName(
    id: String,
    reversed: Boolean,
    corrected: Boolean,
): String = id + (if (reversed) BACK else "") + (if (corrected) FIXED else "") + SUFFIX

/**
 * The core, as far as this needs it, for the route of a [LoadedRoute.load]. What reads answers runs off
 * the thread of the core, see [CoreLane].
 */
internal class RoadLimitsCore(
    /** What to ask the map service about the route. Null when it is not the one loaded. */
    val requests: suspend (load: ULong) -> List<String>?,
    /** Hands the answer to the core and gives back what to keep. Null when it is not one. */
    val take: suspend (load: ULong, answer: ByteArray) -> ByteArray?,
    /**
     * Hands back what was kept. False when the service is still to be asked: the core cannot
     * use it, or it says nothing of surfaces or of junctions.
     */
    val restore: suspend (load: ULong, kept: ByteArray) -> Boolean,
    /** How many turns the route has with what is known of its junctions. Null when it is not the one loaded. */
    val turns: suspend (load: ULong) -> Int? = { null },
)

/** What the core keeps of the roads under the route of a [load]: its limits, and all a check of the route needs. */
class KnownRoads(
    val load: ULong,
    val kept: ByteArray,
)

/** What of the choices decides whether the map service is asked about the roads of a route. */
internal fun Preferences.asksOfRoads(): List<Boolean> = listOf(onlineLookups, wantsRoadData())

/**
 * The speed limits and rough surfaces along the open route. The map service is asked once for a route, and what
 * the core made of its answer is kept on the device, so the route has them with no network. The same answer
 * serves the check of the route.
 */
internal class RoadLimitsKeeper(
    private val state: StateFlow<UiState>,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val online: () -> Boolean,
    /** Sends the requests to the map service. Null when it gave nothing. */
    private val ask: suspend (List<String>) -> ByteArray?,
    private val core: RoadLimitsCore,
    private val folder: File,
    /** Told the turns of a route once its junctions are known: forks are not seen on the line alone. */
    private val counted: (load: ULong, turns: Int) -> Unit = { _, _ -> },
) {
    /**
     * One file access at a time. A load that was replaced can still be writing when the next one
     * clears the folder, and what it writes must not be taken from under it.
     */
    private val files = io.limitedParallelism(1)

    private var loading: Job? = null

    private val known = MutableStateFlow<KnownRoads?>(null)

    /** The roads of the last route they became known of, for its check. */
    val roads: StateFlow<KnownRoads?> = known.asStateFlow()

    /** The route whose limits the core holds. */
    private var held: LoadedRoute? = null

    /** Called when a route is loaded into the core, and when its road data becomes wanted or not. */
    fun refresh() {
        loading?.cancel()
        held = null
        val route = wanted() ?: return
        loading =
            scope.launch {
                // A route driven backwards has its limits the other way round, a corrected one is another line.
                val file = route.id?.let { File(folder, limitsName(it, route.reversed, route.corrected)) }
                if (fromFile(route.load, file) || fromService(route.load, file)) held = route
                core.turns(route.load)?.let { counted(route.load, it) }
                forget(route.id)
            }
    }

    /** Called when a trip starts: asks only if the route has no limits yet, as after opening it offline. */
    fun retry() {
        if (loading?.isActive != true && held?.load != state.value.route?.load) refresh()
    }

    /**
     * The open route, if its road data is wanted: for its limits, or for the check of a line that did not come
     * from the router. Without the consent only what is on the device is read. A trip straight to a place has no road to read.
     */
    private fun wanted(): LoadedRoute? {
        val chosen = state.value.preferences
        return state.value.route?.takeIf {
            it.toPlace == null && (chosen.wantsRoadData() || it.canBeChecked())
        }
    }

    private suspend fun fromFile(
        load: ULong,
        file: File?,
    ): Boolean {
        val kept = file?.let { withContext(files) { read(it) } }
        val whole = kept != null && core.restore(load, kept)
        if (kept != null && whole) known.value = KnownRoads(load, kept)
        return whole
    }

    private suspend fun fromService(
        load: ULong,
        file: File?,
    ): Boolean {
        val allowed = state.value.preferences.onlineLookups && online()
        val answer = if (allowed) core.requests(load)?.let { ask(it) } else null
        val kept = answer?.let { core.take(load, it) }
        if (kept != null) known.value = KnownRoads(load, kept)
        if (kept != null && file != null) withContext(files) { write(file, kept) }
        return kept != null
    }

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "The limits kept cannot be read", e)
            null
        }

    private fun write(
        file: File,
        bytes: ByteArray,
    ) {
        try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the limits")
            // Cut short, a file could still read as the whole of a shorter one.
            file.writeAtomically(bytes)
        } catch (e: IOException) {
            Log.w(TAG, "The limits cannot be kept", e)
        }
    }

    /** Drops what was kept for routes gone from the library. Nothing goes before the library is read. */
    private suspend fun forget(open: String?) {
        val saved = state.value.saved
        if (saved.isEmpty()) return
        val ways = listOf(false, true)
        val keep =
            (saved.map { it.id } + listOfNotNull(open))
                .flatMap { id -> ways.flatMap { reversed -> ways.map { limitsName(id, reversed, it) } } }
                .toSet()
        withContext(files) { folder.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() } }
    }
}

/** The limits as the native core reads them: asked on its [thread], and what is large to read on [compute]. */
internal fun nativeRoadLimitsCore(
    core: () -> Core?,
    thread: CoroutineDispatcher,
    compute: CoroutineDispatcher,
    clock: () -> ULong,
): RoadLimitsCore {
    val lane = CoreLane(thread, compute, core)
    return RoadLimitsCore(
        requests = { load -> withContext(thread) { core()?.roadLimitsRequests(load) } },
        turns = { load -> withContext(thread) { core()?.routeTurns(load)?.toInt() } },
        take = { load, answer ->
            lane.call {
                try {
                    it.takeRoadLimits(load, answer.direct(), clock())
                } catch (e: CoreException) {
                    Log.w(TAG, "The limits cannot be read (${e.javaClass.simpleName})")
                    null
                }
            }
        },
        restore = { load, kept ->
            lane.call {
                try {
                    it.restoreRoadLimits(load, kept.direct(), clock())
                } catch (e: CoreException) {
                    Log.w(TAG, "The limits kept cannot be used (${e.javaClass.simpleName})")
                    false
                }
            } == true
        },
    )
}

/** The keeper of the limits along the open route, for the core and the folders of the app. */
internal fun roadLimitsOf(
    state: StateFlow<UiState>,
    scope: CoroutineScope,
    dispatchers: DriveDispatchers,
    online: () -> Boolean,
    core: () -> Core?,
    clock: () -> ULong,
    files: File,
    counted: (load: ULong, turns: Int) -> Unit,
    ask: suspend (List<String>) -> ByteArray?,
) = RoadLimitsKeeper(
    state,
    scope,
    dispatchers.io,
    online,
    ask,
    nativeRoadLimitsCore(core, dispatchers.core, dispatchers.compute, clock),
    folder = File(files, "limits"),
    counted = counted,
)
