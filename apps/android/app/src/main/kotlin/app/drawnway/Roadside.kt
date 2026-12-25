package app.drawnway

import android.util.Log
import app.drawnway.core.AroundDue
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RoadMarks
import app.drawnway.core.RoadTile
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "Roadside"
private const val DAY_MS = 24L * 60 * 60 * 1000

/** The roadside data is written again every week: a file of it is good for this long. */
private const val FILE_FRESH_MS = 7 * DAY_MS

/** What stands beside a road changes slowly: an answer of a map service is good for this long. */
private const val ANSWER_FRESH_MS = 30 * DAY_MS

/** A file of the roadside data no route asked for in this long is dropped. */
private const val FILE_KEPT_MS = 90 * DAY_MS
private const val FILES = "tiles"

/** What the map service gave no answer about is asked again this often, for the better part of an hour. */
private const val ASKED_AGAIN_MS = 60_000L
private const val ASKED_AGAIN_TIMES = 45

/** A file that could not be had is not asked for again this soon while driving. */
private const val MISSED_WAIT_MS = 10L * 60 * 1000

/** What the core made of the answer of a map service. */
internal sealed interface AnswerTaken {
    /** What the map draws. Null when the answer was not taken. */
    val marks: RoadMarks? get() = null

    data class Taken(
        override val marks: RoadMarks,
    ) : AnswerTaken

    /** It is not such an answer. */
    data object Refused : AnswerTaken

    /** No route is loaded, or another than the one asked about: this says nothing about the answer. */
    data object OtherRoute : AnswerTaken
}

/** The core, as far as this needs it. What reads files and answers runs off the thread of the core, see [CoreLane]. */
internal class RoadsideCore(
    /** The files of the roadside data the loaded route runs through. Empty with no route. */
    val tiles: suspend () -> List<RoadTile>,
    /** Hands those files to the core. Null when they are not such files, or another route was loaded. */
    val takeTiles: suspend (load: ULong, files: List<ByteArray>) -> RoadMarks?,
    /** What to ask a map service about the loaded route. Null with no route. */
    val query: suspend (load: ULong) -> String?,
    /** Hands the answer of a map service to the core. */
    val take: suspend (load: ULong, answer: ByteArray) -> AnswerTaken,
    /** On a drive with no route, the files wanted for where the vehicle is. Null while what was read serves. */
    val around: suspend () -> AroundDue? = { null },
    /** Hands those files to the core, with the place they are for. Null when they are not such files. */
    val takeAround: suspend (List<ByteArray>, Point) -> RoadMarks? = { _, _ -> null },
    /** On a drive with no route, what to ask of the road the vehicle is on. Null while the last answer serves. */
    val roadHere: suspend () -> String? = { null },
    /** Hands the answer to the core. Empty when there was none. */
    val takeRoadHere: suspend (ByteArray) -> Unit = {},
)

/** Asks the core of the drive on its own [thread], and hands it what is large to read on [compute]. */
internal fun roadsideCore(
    thread: CoroutineDispatcher,
    compute: CoroutineDispatcher,
    core: () -> Core?,
    clock: () -> ULong,
): RoadsideCore {
    val lane = CoreLane(thread, compute, core)
    return RoadsideCore(
        tiles = { withContext(thread) { core()?.roadTiles().orEmpty() } },
        takeTiles = { load, files ->
            lane.call {
                try {
                    it.setRoadTiles(load, files, clock())
                } catch (_: CoreException) {
                    null
                }
            }
        },
        query = { load -> withContext(thread) { core()?.roadPointsQuery(load) } },
        around = { withContext(thread) { core()?.aroundDue() } },
        takeAround = { files, at ->
            lane.call {
                try {
                    it.setAroundTiles(files, at, clock())
                } catch (_: CoreException) {
                    null
                }
            }
        },
        roadHere = { withContext(thread) { core()?.roadHereQuery() } },
        takeRoadHere = { answer -> withContext(thread) { core()?.setRoadHere(answer.direct(), clock()) } },
        take = { load, answer ->
            lane.call {
                try {
                    AnswerTaken.Taken(it.setRoadPoints(load, answer.direct(), clock()))
                } catch (_: CoreException.BadRouteFile) {
                    AnswerTaken.Refused
                } catch (_: CoreException) {
                    AnswerTaken.OtherRoute
                }
            } ?: AnswerTaken.OtherRoute
        },
    )
}

/** Where what stands beside the roads comes from. Each is null when it gave nothing. */
internal class RoadsideSources(
    /** A file of the roadside data published for the app, by its place among the map tiles. */
    val file: suspend (RoadTile) -> ByteArray?,
    /** A map service asked about one route, used when the files cannot be had. */
    val ask: suspend (String) -> ByteArray?,
    /** The router on the device, asked which road a few positions are on. Null outside the regions kept. */
    val match: suspend (String) -> ByteArray? = { null },
)

/** Reads the published files and the map service through the pacing of [service]. */
internal fun roadsideOf(
    state: MutableStateFlow<UiState>,
    scope: CoroutineScope,
    dispatchers: DriveDispatchers,
    service: RoadService,
    core: RoadsideCore,
    files: File,
    after: suspend (LoadedRoute) -> Boolean,
): Roadside {
    val sources =
        RoadsideSources(
            file = { tile -> service.file("${BuildConfig.ROADSIDE_DATA_URL}${tile.x}/${tile.y}.csv").bytes },
            ask = { query -> service.beside(query).bytes },
            match = { request -> service.matchOnDevice(request)?.bytes },
        )
    return Roadside(state, scope, dispatchers.io, sources, core, File(files, "roadside"), System::currentTimeMillis, after)
}

/**
 * The speed cameras and traffic lights beside the open route. They come from files published
 * for the app, one for each part of the map, kept on the device and shared by every route
 * through that part: the route itself is told to nobody. The files cover some countries. Where
 * one is missing a map service is asked about the route, and its answer is kept with the route.
 */
internal class Roadside(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val sources: RoadsideSources,
    private val core: RoadsideCore,
    private val folder: File,
    private val wallClock: () -> Long,
    /**
     * What else is asked about a route once its road points are in, cancelled with them when another takes its
     * place. False when it had no answer and is to be asked again.
     */
    private val afterPoints: suspend (LoadedRoute) -> Boolean = { true },
) {
    private var loading: Job? = null
    private var matching: Job? = null

    /** Whether the map service was asked about the open route and gave no answer. */
    private var unanswered = false

    /** Whether the driver lets the app ask for what is not on the device. */
    private val mayAsk: Boolean get() = state.value.preferences.onlineLookups

    /** The files the open route reads. They stay, however old, while it does. */
    private var inUse: Set<String> = emptySet()

    /** When each file that could not be had on a drive with no route was last asked for. */
    private val missed = mutableMapOf<String, Long>()

    /** Called when a route opens, and when the driver turns the marks on or off. */
    fun refresh() {
        loading?.cancel()
        val route = state.value.route
        state.update { it.copy(roadMarks = null) }
        if (route == null || route.toPlace != null) return
        loading =
            scope.launch {
                var marked = !state.value.preferences.wantsRoadMarks()
                var settled = false
                repeat(ASKED_AGAIN_TIMES) {
                    if (!marked) marked = mark(route)
                    if (!settled) settled = afterPoints(route)
                    if (marked && settled) return@launch
                    // A service that failed is left alone for minutes, so few of these reach one.
                    delay(ASKED_AGAIN_MS)
                }
            }
    }

    /** False when the marks are missing for want of an answer, which may come later. */
    private suspend fun mark(route: LoadedRoute): Boolean {
        unanswered = false
        val marks = fromFiles(route.load) ?: fromService(route.load, route.id)
        // A route opened meanwhile, this one again or backwards too, has marks of its own on the way.
        state.update {
            if (it.route?.id == route.id && it.route?.load == route.load) it.copy(roadMarks = marks) else it
        }
        forget(route.id)
        return marks != null || !unanswered
    }

    /**
     * Called at each position of a drive with no route: reads what is around once the core asks
     * for it, one reading at a time. There is no route to ask a map service about, so where the
     * files do not reach nothing is told.
     */
    fun follow() {
        matchRoad()
        if (loading?.isActive == true || !state.value.preferences.wantsRoadMarks()) return
        loading =
            scope.launch {
                val due = core.around() ?: return@launch
                inUse = due.tiles.map(::nameOf).toSet()
                val files = due.tiles.mapNotNull { fileWhileDriving(it) }
                val marks = if (files.isEmpty()) null else core.takeAround(files, due.at)
                if (marks != null) state.update { if (it.freeDrive) it.copy(roadMarks = marks) else it }
            }
    }

    /** The limit of the road the vehicle is on comes from the regions kept: where it drives is told to nobody. */
    private fun matchRoad() {
        if (matching?.isActive == true) return
        matching =
            scope.launch {
                val request = core.roadHere() ?: return@launch
                core.takeRoadHere(sources.match(request) ?: ByteArray(0))
            }
    }

    private suspend fun fileWhileDriving(tile: RoadTile): ByteArray? {
        val name = nameOf(tile)
        val last = missed[name]
        if (last != null && wallClock() - last < MISSED_WAIT_MS) return withContext(io) { read(File(File(folder, FILES), name)) }
        val file = fileOf(tile)
        if (file == null && mayAsk) missed[name] = wallClock() else missed.remove(name)
        return file
    }

    /** Null when a file the route needs could not be had, new or old. */
    private suspend fun fromFiles(load: ULong): RoadMarks? {
        val tiles = core.tiles()
        inUse = tiles.map(::nameOf).toSet()
        val files = tiles.map { tile -> fileOf(tile) ?: return null }
        return if (files.isEmpty()) null else core.takeTiles(load, files)
    }

    private suspend fun fileOf(tile: RoadTile): ByteArray? {
        val kept = File(File(folder, FILES), nameOf(tile))
        val old = withContext(io) { read(kept) }
        if (old != null && wallClock() - kept.lastModified() < FILE_FRESH_MS) return old
        val fresh = if (mayAsk) sources.file(tile) else null
        if (fresh != null) withContext(io) { write(kept, fresh) }
        return fresh ?: old
    }

    private suspend fun fromService(
        load: ULong,
        id: String?,
    ): RoadMarks? {
        val kept = id?.let { File(folder, "$it.json") }
        val old = kept?.let { withContext(io) { read(it) } }
        val young = kept != null && wallClock() - kept.lastModified() < ANSWER_FRESH_MS
        val current = old?.takeIf { young }
        return when (val taken = current?.let { core.take(load, it) }) {
            is AnswerTaken.Taken -> {
                taken.marks
            }

            // Refused for the route, not for what it holds: it stays.
            AnswerTaken.OtherRoute -> {
                null
            }

            AnswerTaken.Refused -> {
                // Left there, a kept answer the core refuses would hide the marks until it aged out.
                withContext(io) { kept.delete() }
                askService(load, kept)
            }

            null -> {
                askService(load, kept) ?: old?.let { core.take(load, it).marks }
            }
        }
    }

    /** One request. An answer the core does not take is not kept, and what was kept before stays. */
    private suspend fun askService(
        load: ULong,
        kept: File?,
    ): RoadMarks? {
        if (!mayAsk) return null
        val query = core.query(load) ?: return null
        val asked = sources.ask(query)
        unanswered = asked == null
        val marks = asked?.let { core.take(load, it).marks }
        if (marks != null && kept != null) withContext(io) { write(kept, asked) }
        return marks
    }

    private fun nameOf(tile: RoadTile) = "${tile.x}-${tile.y}.csv"

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "What was kept of the roadside cannot be read", e)
            null
        }

    private fun write(
        file: File,
        bytes: ByteArray,
    ) {
        try {
            val parent = file.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) throw IOException("no folder for the roadside")
            file.writeBytes(bytes)
        } catch (e: IOException) {
            Log.w(TAG, "The roadside cannot be kept", e)
        }
    }

    /** Drops the answers kept for routes gone from the library, and files long out of date. */
    private suspend fun forget(open: String?) {
        val keep =
            state.value.saved
                .map { it.id }
                .toSet() + listOfNotNull(open)
        val libraryRead = state.value.saved.isNotEmpty()
        val now = wallClock()
        withContext(io) {
            // Nothing of a route goes before the library is read.
            if (libraryRead) {
                folder.listFiles()?.filter { it.isFile && it.name.removeSuffix(".json") !in keep }?.forEach { it.delete() }
            }
            val reading = inUse
            File(folder, FILES).listFiles()?.filter { it.name !in reading && now - it.lastModified() > FILE_KEPT_MS }?.forEach {
                it.delete()
            }
        }
    }
}
