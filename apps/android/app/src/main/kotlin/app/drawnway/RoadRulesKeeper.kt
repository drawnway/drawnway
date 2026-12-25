package app.drawnway

import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.OwnToll
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "RoadRules"

/** The folder of the answers, by the id of the route. */
internal const val ROAD_RULES = "route-rules"

/** The answers of versions before, which tell of no tolls. One serves until the route has a new one. */
private const val ROAD_RULES_OLD = "road-rules"
private const val DAY_MS = 24L * 60 * 60 * 1000

/** Hours and zones change seldom: an answer of the map service is good for this long. */
private const val RULES_FRESH_MS = 30 * DAY_MS

/** An answer of a route gone from the library is dropped, and any this old. */
private const val RULES_KEPT_MS = 90 * DAY_MS

/** What the core made of an answer about the rules of a route. */
internal enum class RulesTaken { Taken, Refused, OtherRoute }

/** The core, as far as this needs it. */
internal class RoadRulesCore(
    /** What to ask the map service about the route of a load. Null when it is not the loaded one. */
    val query: suspend (load: ULong) -> String?,
    /** Hands the answer of the map service to the core. */
    val take: suspend (load: ULong, answer: ByteArray) -> RulesTaken,
)

/** Asks the core on its own [thread], and hands it what is large to read on [compute]. */
internal fun roadRulesCore(
    thread: CoroutineDispatcher,
    compute: CoroutineDispatcher,
    core: () -> Core?,
    clock: () -> ULong,
    paid: () -> List<OwnToll>,
    told: (RouteTolls) -> Unit,
): RoadRulesCore {
    val lane = CoreLane(thread, compute, core)
    return RoadRulesCore(
        query = { load -> withContext(thread) { core()?.roadRulesQuery(load) } },
        take = { load, answer ->
            lane.call {
                try {
                    told(RouteTolls(load, it.setRoadRules(load, answer.direct(), paid(), clock()).tolls))
                    RulesTaken.Taken
                } catch (e: CoreException.BadRouteFile) {
                    Log.w(TAG, "The answer about the rules of the route was refused", e)
                    RulesTaken.Refused
                } catch (e: CoreException) {
                    Log.i(TAG, "The rules are of a route no longer loaded (${e.javaClass.simpleName})")
                    RulesTaken.OtherRoute
                }
            } ?: RulesTaken.OtherRoute
        },
    )
}

/** The keeper of a drive: the map service that tells what is beside a route, and the answers kept under [files]. */
internal fun roadRulesKeeper(
    state: MutableStateFlow<UiState>,
    dispatchers: DriveDispatchers,
    service: RoadService,
    core: () -> Core?,
    clock: () -> ULong,
    files: File,
    wallClock: () -> Long = System::currentTimeMillis,
): RoadRulesKeeper =
    RoadRulesKeeper(
        state,
        dispatchers.io,
        ask = { query -> service.beside(query).bytes },
        core =
            roadRulesCore(dispatchers.core, dispatchers.compute, core, clock, { state.value.preferences.ownTolls }) { tolls ->
                state.update { it.copy(tolls = tolls) }
            },
        folder = File(files, ROAD_RULES),
        wallClock = wallClock,
    )

/** What of the choices makes the limits of some hours, the low emission zones and the tolls of use. */
internal fun Preferences.wantsRoadRules(): Boolean = timedLimits || lowEmissionAlerts || schoolAlerts || tollAlerts

/**
 * The limits of some hours, the low emission zones and the tolls along the open route, asked of the map
 * service once for the route and kept with it. The route is sent only with online lookups on.
 */
internal class RoadRulesKeeper(
    private val state: StateFlow<UiState>,
    private val io: CoroutineDispatcher,
    private val ask: suspend (String) -> ByteArray?,
    private val core: RoadRulesCore,
    private val folder: File,
    private val wallClock: () -> Long,
) {
    private val before = File(folder.parentFile, ROAD_RULES_OLD)

    /**
     * Cancelled by the caller when another route takes the place of this one. False when the map service
     * gave no answer, and asking later may bring one.
     */
    suspend fun fetch(route: LoadedRoute): Boolean {
        if (!state.value.preferences.wantsRoadRules()) return true
        val kept = route.id?.let { File(folder, "$it.json") }
        val old = kept?.let { withContext(io) { read(it) ?: read(File(before, it.name)) } }
        val young = kept != null && wallClock() - kept.lastModified() < RULES_FRESH_MS
        val current = old?.takeIf { young }
        if (current != null && core.take(route.load, current) != RulesTaken.Refused) return true
        val answered = askService(route, kept, old?.takeIf { !young })
        forget(route.id)
        return answered
    }

    /** Hands the core what the map service says now, or [old] when that is of no use. */
    private suspend fun askService(
        route: LoadedRoute,
        kept: File?,
        old: ByteArray?,
    ): Boolean {
        val query = if (state.value.preferences.onlineLookups) core.query(route.load) else null
        val fresh = query?.let { ask(it) }
        if (fresh != null && core.take(route.load, fresh) == RulesTaken.Taken) {
            if (kept != null) withContext(io) { write(kept, fresh) }
        } else if (old != null) {
            core.take(route.load, old)
        }
        return fresh != null || query == null
    }

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "What was kept of the rules cannot be read", e)
            null
        }

    private fun write(
        file: File,
        bytes: ByteArray,
    ) {
        try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the rules")
            file.writeBytes(bytes)
            File(before, file.name).delete()
        } catch (e: IOException) {
            Log.w(TAG, "The rules cannot be kept", e)
        }
    }

    private suspend fun forget(open: String?) {
        val saved =
            state.value.saved
                .map { it.id }
                .toSet()
        val now = wallClock()
        withContext(io) {
            listOf(folder, before)
                .flatMap { it.listFiles().orEmpty().toList() }
                .filter {
                    val id = it.name.removeSuffix(".json")
                    // Nothing of a route goes before the library is read.
                    now - it.lastModified() > RULES_KEPT_MS || (saved.isNotEmpty() && id != open && id !in saved)
                }.forEach { it.delete() }
        }
    }
}
