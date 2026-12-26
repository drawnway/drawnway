package app.drawnway

import android.util.Log
import app.drawnway.core.AroundDue
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RoadTile
import app.drawnway.core.hoursTilesInBox
import app.drawnway.region.Regions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "ClosedRoads"
private const val DAY_MS = 24L * 60 * 60 * 1000

/** The files are written again every week. */
private const val FRESH_MS = 7 * DAY_MS

/** A file that nothing brought again in this long is dropped. */
private const val KEPT_MS = 180 * DAY_MS

/** After a file could not be had the network is left alone for this long. */
private const val MISSED_WAIT_MS = 60_000L

/** The tiles that have a file at all. In every other no road closes. */
private const val LIST = "tiles.txt"

/** The files for a few tiles, all there are, and whether each was as new as it gets. */
internal class ClosedFiles(
    val files: List<ByteArray>,
    val fresh: Boolean,
)

/**
 * The roads that close at some hours, in the files published for the app: one for each part of the
 * map that has any. They stay on the device, so a closure is known with no network too, and which
 * road is asked about is told to nobody.
 */
internal class ClosedRoads(
    private val folder: File,
    private val io: CoroutineDispatcher,
    /** A published file, by its name under the folder of closed roads. */
    private val fetch: suspend (String) -> ByteArray?,
    /** Whether the driver lets the app ask for what is not on the device. */
    private val mayAsk: () -> Boolean,
    private val wallClock: () -> Long,
) {
    private val gate = Mutex()
    private var missedAt: Long? = null

    /**
     * What is known of [tiles], or null when that of one of them is not: a road of it may be closed.
     * With [ask] what is missing or a week old is brought first.
     */
    suspend fun of(
        tiles: List<RoadTile>,
        ask: Boolean,
    ): ClosedFiles? =
        gate.withLock {
            val list = kept(LIST, LIST, ask) ?: return null
            val listed =
                list.first
                    .decodeToString()
                    .lineSequence()
                    .toSet()
            val files =
                tiles.filter { "${it.x}/${it.y}" in listed }.map { tile ->
                    kept("${tile.x}-${tile.y}.json", "${tile.x}/${tile.y}.json", ask) ?: return null
                }
            ClosedFiles(files.map { it.first }, list.second && files.all { it.second })
        }

    /** The file and whether it is new, or null when it cannot be had. */
    private suspend fun kept(
        name: String,
        path: String,
        ask: Boolean,
    ): Pair<ByteArray, Boolean>? {
        val file = File(folder, name)
        val old = withContext(io) { read(file) }
        if (old != null && wallClock() - file.lastModified() < FRESH_MS) return old to true
        val waits = missedAt?.let { wallClock() - it < MISSED_WAIT_MS } == true
        val fresh = if (ask && mayAsk() && !waits) fetch(path).also { missedAt = if (it == null) wallClock() else null } else null
        if (fresh == null) return old?.let { it to false }
        withContext(io) {
            write(file, fresh)
            if (name == LIST) folder.listFiles()?.filter { wallClock() - it.lastModified() > KEPT_MS }?.forEach(File::delete)
        }
        return fresh to true
    }

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "What was kept of the closed roads cannot be read", e)
            null
        }

    private fun write(
        file: File,
        bytes: ByteArray,
    ) {
        val part = File(folder, "${file.name}.part")
        try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the closed roads")
            part.writeBytes(bytes)
            // Put in place whole: half a file would be no file of closed roads.
            if (!part.renameTo(file)) throw IOException("the file cannot take its place")
        } catch (e: IOException) {
            Log.w(TAG, "The closed roads cannot be kept", e)
        }
    }
}

/** Keeps the files for the regions on the device, so that a closure is known there with no network. */
internal suspend fun ClosedRoads.keepFor(
    outlines: Collection<List<List<Point>>>,
    tilesIn: (Point, Point) -> List<RoadTile>,
) {
    for (points in outlines.map { it.flatten() }.filter { it.isNotEmpty() }) {
        val low = Point(points.minOf { it.lat }, points.minOf { it.lng })
        val high = Point(points.maxOf { it.lat }, points.maxOf { it.lng })
        of(tilesIn(low, high), ask = true)
    }
}

/** On a drive with no route, hands the core the closed roads of the area once it wants them, one reading at a time. */
internal class ClosedAround(
    private val scope: CoroutineScope,
    private val roads: ClosedRoads,
    private val due: suspend () -> AroundDue?,
    private val take: suspend (List<ByteArray>, Point) -> Unit,
) {
    private var reading: Job? = null

    /** Called at each position. */
    fun follow() {
        if (reading?.isActive == true) return
        reading =
            scope.launch {
                val wanted = due() ?: return@launch
                roads.of(wanted.tiles, ask = true)?.let { take(it.files, wanted.at) }
            }
    }
}

internal fun closedRoadsOf(
    files: File,
    io: CoroutineDispatcher,
    state: StateFlow<UiState>,
    wallClock: () -> Long,
    fetch: suspend (String) -> ByteArray?,
) = ClosedRoads(
    File(files, "closed"),
    io,
    fetch = { path -> fetch(BuildConfig.CLOSED_ROADS_URL + path) },
    mayAsk = { state.value.preferences.onlineLookups },
    wallClock,
)

internal fun closedAroundOf(
    scope: CoroutineScope,
    roads: ClosedRoads,
    dispatchers: DriveDispatchers,
    core: () -> Core?,
    state: StateFlow<UiState>,
    clock: () -> ULong,
): ClosedAround {
    val lane = CoreLane(dispatchers.core, dispatchers.compute, core)
    return ClosedAround(
        scope,
        roads,
        due = { withContext(dispatchers.core) { core()?.closedDue() } },
        take = { files, at ->
            lane.call {
                try {
                    it.setClosedAround(files, at, state.value.preferences.routeOptions, clock())
                } catch (e: CoreException) {
                    Log.w(TAG, "The closed roads were refused (${e.javaClass.simpleName})")
                }
            }
        },
    )
}

/** Each time a region is kept, and when the app starts, brings what closes in the regions on the device. */
internal suspend fun keepClosedRoads(
    regions: Regions,
    roads: ClosedRoads,
) = regions.state
    .map { now -> now.rows.filter { it.keptBytes > 0 }.mapTo(HashSet()) { it.entry.id } }
    .distinctUntilChanged()
    .filter { it.isNotEmpty() }
    .collect { kept -> roads.keepFor(regions.outlines().filterKeys { it in kept }.values, ::hoursTilesInBox) }
