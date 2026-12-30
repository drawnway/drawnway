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
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "ClosedRoads"

/** With the wait doubled each time, the last try is about an hour after the first. */
private const val MOST_FILLS = 7

/**
 * Keeps the files for the regions on the device, so that a closure is known there with no network.
 * One at a time, so that a drive that asks for its own waits for no more than one. False when any
 * of them is still missing or old.
 */
internal suspend fun TileFiles.keepFor(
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
    private val roads: TileFiles,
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
) = TileFiles(
    File(files, "closed"),
    io,
    fetch = { path -> fetch(BuildConfig.CLOSED_ROADS_URL + path) },
    mayAsk = { state.value.preferences.onlineLookups },
    wallClock,
)

internal fun closedAroundOf(
    scope: CoroutineScope,
    roads: TileFiles,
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
    roads: TileFiles,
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
