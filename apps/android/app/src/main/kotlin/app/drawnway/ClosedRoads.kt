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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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

/** With the wait doubled each time, the last try is about an hour after the first. */
private const val MOST_FILLS = 7

/** As the list writes a tile: `47/72`. */
private val TILE_NAME = Regex("""\d{1,3}/\d{1,3}""")

/** Enough of a file to tell a web page by. */
private const val PAGE_START = 64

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
    private val notKept: (IOException) -> Unit = { Log.w(TAG, "The closed roads cannot be kept", it) },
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
    ): ClosedFiles? {
        // What is on the device waits for no download of another part of the map.
        val here = read(tiles, ask = false)
        return if (!ask || here?.fresh == true) here else gate.withLock { read(tiles, ask = true) }
    }

    private suspend fun read(
        tiles: List<RoadTile>,
        ask: Boolean,
    ): ClosedFiles? {
        val list = kept(LIST, LIST, ask) ?: return null
        val listed = list.first.tileNames()
        val files =
            tiles.filter { "${it.x}/${it.y}" in listed }.map { tile ->
                kept("${tile.x}-${tile.y}.json", "${tile.x}/${tile.y}.json", ask) ?: return null
            }
        return ClosedFiles(files.map { it.first }, list.second && files.all { it.second })
    }

    /** The file and whether it is new, or null when it cannot be had. */
    private suspend fun kept(
        name: String,
        path: String,
        ask: Boolean,
    ): Pair<ByteArray, Boolean>? {
        val file = File(folder, name)
        // The time first: a file replaced in between is then taken for older than it is, never for newer.
        val writtenAt = file.lastModified()
        val old = withContext(io) { read(file) }
        if (old != null && wallClock() - writtenAt < FRESH_MS) return old to true
        val waits = missedAt?.let { wallClock() - it < MISSED_WAIT_MS } == true
        val asks = ask && !waits && mayAsk()
        val fresh =
            if (asks) {
                fetch(path)?.takeIf { it.isPublished(name) }.also { missedAt = if (it == null) wallClock() else null }
            } else {
                null
            }
        if (fresh == null) return old?.let { it to false }
        val written =
            withContext(io) {
                if (name == LIST) folder.listFiles()?.filter { wallClock() - it.lastModified() > KEPT_MS }?.forEach(File::delete)
                write(file, fresh)
            }
        // Of use now. What is not on the device has to be brought again.
        return fresh to written
    }

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "What was kept of the closed roads cannot be read", e)
            null
        }

    /** Whether the file is in its place. */
    private fun write(
        file: File,
        bytes: ByteArray,
    ): Boolean {
        val part = File(folder, "${file.name}.part")
        return try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the closed roads")
            part.writeBytes(bytes)
            // Put in place whole: half a file would be no file of closed roads.
            if (!part.renameTo(file)) throw IOException("the file cannot take its place")
            true
        } catch (e: IOException) {
            notKept(e)
            false
        }
    }

    private fun ByteArray.tileNames(): Set<String> =
        decodeToString().lineSequence().map(String::trim).filterTo(HashSet(), String::isNotEmpty)

    /** Whether it is what is published, and not the page of a network that wants a login, which would say that no road closes. */
    private fun ByteArray.isPublished(name: String): Boolean =
        if (name == LIST) {
            tileNames().let { names -> names.isNotEmpty() && names.all(TILE_NAME::matches) }
        } else {
            isNotEmpty() && !decodeToString(endIndex = minOf(size, PAGE_START)).trimStart().startsWith('<')
        }
}

/**
 * Keeps the files for the regions on the device, so that a closure is known there with no network.
 * One at a time, so that a drive that asks for its own waits for no more than one. False when any
 * of them is still missing or old.
 */
internal suspend fun ClosedRoads.keepFor(
    outlines: Collection<List<List<Point>>>,
    tilesIn: (Point, Point) -> List<RoadTile>,
): Boolean {
    val tiles =
        outlines.map { it.flatten() }.filter { it.isNotEmpty() }.flatMapTo(LinkedHashSet()) { points ->
            val low = Point(points.minOf { it.lat }, points.minOf { it.lng })
            val high = Point(points.maxOf { it.lat }, points.maxOf { it.lng })
            tilesIn(low, high)
        }
    return tiles.count { of(listOf(it), ask = true)?.fresh != true } == 0
}

/** Tries [fill] again while it is not done, each time after a longer wait, and then leaves it for the next start. */
internal suspend fun untilFilled(fill: suspend () -> Boolean) {
    var wait = MISSED_WAIT_MS
    repeat(MOST_FILLS) {
        if (fill()) return
        delay(wait)
        wait *= 2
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

/** When the app starts, a region is kept or lookups are allowed, brings what closes in the regions on the device. */
internal suspend fun keepClosedRoads(
    regions: Regions,
    roads: ClosedRoads,
    state: StateFlow<UiState>,
) {
    val kept = regions.state.map { now -> now.rows.filter { it.keptBytes > 0 }.mapTo(HashSet()) { it.entry.id } }
    val allowed = state.map { it.preferences.onlineLookups }
    combine(kept, allowed) { ids, may -> ids.takeIf { may }.orEmpty() }
        .distinctUntilChanged()
        .collectLatest { ids ->
            if (ids.isEmpty()) return@collectLatest
            untilFilled { roads.keepFor(regions.outlines().filterKeys { it in ids }.values, ::hoursTilesInBox) }
        }
}
