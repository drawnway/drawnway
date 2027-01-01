package app.drawnway

import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.DriveState
import app.drawnway.core.FloodPlace
import app.drawnway.core.FloodStretch
import app.drawnway.core.Floods
import app.drawnway.core.OfficialWarning
import app.drawnway.core.Point
import app.drawnway.core.WarningSource
import app.drawnway.core.floodTiles
import app.drawnway.core.floodsAlong
import app.drawnway.core.lineAround
import app.drawnway.core.wetStretches
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

private const val TAG = "Floods"

/** A trip this short is everywhere now. */
private const val AT_ONCE_S = 1.0

/** As the list of what floods writes a tile, with who tells of it before: `osm/47/72`. */
private val FLOOD_TILE_NAME = Regex("""[a-z0-9]{1,20}/\d{1,3}/\d{1,3}""")

/** A way to look for places that flood on, by who leaves now. */
internal class FloodWay(
    val line: List<Point>,
    val seconds: Double?,
    val lengthM: Double,
)

/** What floods on a way where it rains hard now, and who told of the rain. */
class WayFloods(
    val line: List<Point>,
    val floods: Floods,
    /** The forecast was asked, and not only the official warnings. */
    val byForecast: Boolean = false,
    val agencies: List<WarningSource> = emptyList(),
    /** It rains hard or a warning holds somewhere on it, whether or not a place there floods. */
    val wet: Boolean = true,
    /** What floods around the vehicle on a drive with no route, and not on a way. */
    val around: Boolean = false,
)

/**
 * Finds the places that flood on a way, only where it rains hard or an official warning of flooding
 * holds. With neither, nothing of such places is asked for or shown.
 */
internal class FloodFinder(
    private val weather: RouteWeather,
    private val files: TileFiles,
    private val preferences: () -> Preferences,
    private val compute: CoroutineDispatcher,
    private val notRead: (CoreException) -> Unit = { Log.w(TAG, "What floods on a way cannot be read (${it.javaClass.simpleName})") },
) {
    /** For each of [ways], all between the same places. Null when it is not known. */
    suspend fun on(ways: List<FloodWay>): List<WayFloods>? =
        try {
            if (preferences().onlineLookups) ways.firstOrNull()?.let { found(it, ways) } else null
        } catch (e: CoreException) {
            notRead(e)
            null
        }

    private suspend fun found(
        first: FloodWay,
        ways: List<FloodWay>,
    ): List<WayFloods>? {
        // A rough place of the way goes to a service only for the driver who said yes to that.
        val sendsPlaces = preferences().weatherAhead
        val forecast = if (sendsPlaces) weather.forecast(first.line, first.seconds) else null
        val warned = (if (sendsPlaces) weather.warnings else weather.openWarnings)(first.line, first.seconds)
        if (forecast == null && warned == null) return null
        val onFirst = warned?.ahead.orEmpty()
        val readable = warned?.unread.isNullOrEmpty()
        val warnings = ways.map { way -> if (way === first) onFirst else warningsOn(way, first, onFirst, readable) }
        val wet =
            withContext(compute) {
                ways.zip(warnings) { way, told -> wetStretches(forecast?.ahead.orEmpty(), way.lengthM / first.lengthM, told) }
            }
        // Dry by an answer that is missing or lacks a place is not known to be dry.
        val unread = sendsPlaces && (forecast == null || forecast.knownToM != null)
        val partial = unread || warned?.complete == false
        val floods = if (partial && wet.all { it.isEmpty() }) null else floodsOn(ways, wet)
        if (floods == null) return null
        return ways.mapIndexed { at, way ->
            val agencies = warnings[at].filter { it.floods }.map { it.source }.distinct()
            WayFloods(way.line, floods[at], forecast != null, agencies, wet = wet[at].isNotEmpty())
        }
    }

    /** Asked of the services that learn no place. Those that do were asked about the [first] way, which tells enough of one beside it. */
    private suspend fun warningsOn(
        way: FloodWay,
        first: FloodWay,
        onFirst: List<OfficialWarning>,
        readable: Boolean,
    ): List<OfficialWarning> {
        val scale = way.lengthM / first.lengthM
        // With an answer that cannot be read there is no use in asking again for each way.
        val asked = if (readable) weather.openWarnings(way.line, way.seconds) else null
        return asked?.ahead
            ?: onFirst.map { it.copy(fromM = it.fromM * scale, toM = it.toM * scale) }
    }

    private suspend fun floodsOn(
        ways: List<FloodWay>,
        wet: List<List<FloodStretch>>,
    ): List<Floods>? {
        val tiles = withContext(compute) { ways.zip(wet).flatMap { (way, parts) -> floodTiles(way.line, parts) }.distinct() }
        if (tiles.isEmpty()) return ways.map { Floods(emptyList(), 0.0, emptyList(), emptyList(), emptyList()) }
        val found = files.of(tiles, ask = true)?.files ?: return null
        return try {
            withContext(compute) { ways.zip(wet) { way, parts -> floodsAlong(found, way.line, parts) } }
        } catch (e: CoreException) {
            files.forget(tiles)
            throw e
        }
    }
}

/** Whether the driver is told of places that flood, on the map and by voice. */
internal val Preferences.tellsFloods: Boolean get() = floodAlerts && roadAlerts && onlineLookups

/** Where places that flood are looked for. */
private sealed interface Watched {
    fun isStill(other: Watched?): Boolean

    /** A way on the screen, by the line it is known by, and whether it is being driven. */
    class OnWay(
        val way: FloodWay,
        val route: LoadedRoute?,
        val driving: Boolean,
        val byForecast: Boolean,
    ) : Watched {
        override fun isStill(other: Watched?): Boolean =
            other is OnWay && way.line === other.way.line && driving == other.driving && byForecast == other.byForecast
    }

    /** Around the vehicle, on a drive with no route. */
    data class Around(
        val byForecast: Boolean,
    ) : Watched {
        override fun isStill(other: Watched?): Boolean = this == other
    }
}

/** Where the places that flood matter now. */
private fun UiState.floodsWatched(): Watched? =
    when {
        !preferences.tellsFloods || demo -> null
        !freeDrive -> floodWay()
        phase == Phase.Driving -> Watched.Around(preferences.weatherAhead)
        else -> null
    }

private fun UiState.floodWay(): Watched? {
    val byForecast = preferences.weatherAhead
    val choice = plan.lookedAt?.choice ?: plan.chosen
    val open = route?.takeIf { it.toPlace == null && (phase == Phase.Ready || phase == Phase.Driving) }
    return when {
        plan.choosing -> {
            choice?.let {
                Watched.OnWay(FloodWay(it.line, it.timeS.takeIf { s -> s > 0 }, it.lengthM), null, false, byForecast)
            }
        }

        else -> {
            open?.let { Watched.OnWay(FloodWay(it.line, it.seconds, it.lengthMeters), it, phase == Phase.Driving, byForecast) }
        }
    }
}

/** What floods on the way shown or around, or null while nothing is to be shown of it. */
internal val UiState.floodsNow: WayFloods?
    get() =
        when (val watched = floodsWatched()) {
            is Watched.OnWay -> floods?.takeIf { it.line === watched.way.line && it.floods.ahead.isNotEmpty() }
            is Watched.Around -> floods?.takeIf { it.around && it.floods.places.isNotEmpty() }
            null -> null
        }

/** What a drive with no route asks of the core about the places that flood around it. */
internal class FloodCore(
    /** Where they are wanted for now. Null while what was found still serves. */
    val due: suspend () -> Point?,
    /** With no place they are forgotten, and [due] at once. */
    val take: suspend (List<FloodPlace>, Point?) -> Unit,
)

/** Keeps what floods on the way shown up to date, and has the core tell of it during a trip. */
internal class FloodWatch(
    private val state: MutableStateFlow<UiState>,
    private val drive: Flow<DriveState?>,
    private val find: suspend (List<FloodWay>) -> List<WayFloods>?,
    /** The stretches, in meters along the whole route. */
    private val tell: (List<FloodStretch>) -> Unit,
    private val around: FloodCore,
) {
    private var told = false
    private var handed = false

    suspend fun follow() {
        state
            .map { it.floodsWatched() }
            .distinctUntilChanged { old, new -> new?.isStill(old) ?: (old == null) }
            .collectLatest { watched ->
                when (watched) {
                    is Watched.OnWay -> watch(watched)
                    is Watched.Around -> watchAround()
                    null -> forget()
                }
            }
    }

    /** Nobody is to be told any more: what the core holds would still be said. */
    private suspend fun forget() {
        if (told) tell(emptyList())
        told = false
        if (handed) around.take(emptyList(), null)
        handed = false
    }

    private suspend fun watchAround() {
        // What a drive before this one had around it is not here, nor what was found before a switch changed.
        state.update { it.copy(floods = null) }
        forget()
        var at = nextPlace()
        while (true) {
            val known = lookAround(at)
            // Farther on there are other places, and where the vehicle stands the rain may begin or end.
            val farther =
                withTimeoutOrNull(if (known) WEATHER_EVERY_MS else WEATHER_AGAIN_MS) { if (known) nextPlace() else awaitCancellation() }
            at = farther ?: drive.filterNotNull().first().position
        }
    }

    private suspend fun nextPlace(): Point = drive.filterNotNull().mapNotNull { around.due() }.first()

    private suspend fun lookAround(at: Point): Boolean {
        val found = find(listOf(FloodWay(lineAround(at), AT_ONCE_S, 1.0)))?.firstOrNull() ?: return false
        val shown = with(found) { WayFloods(line, floods, byForecast, agencies, wet, around = true) }
        state.update { it.copy(floods = shown) }
        // Cut short, the core may have them all the same.
        handed = true
        around.take(shown.floods.places, at)
        return true
    }

    private suspend fun watch(watched: Watched.OnWay) {
        val route = watched.route.takeIf { watched.driving }
        // The position held now may be of the route before: the next one is of this route.
        var now = if (route == null) null else drive.drop(1).filterNotNull().first()
        while (true) {
            val known = if (route == null || now == null) look(watched.way) else lookAhead(route, now.remainingM)
            delay(if (known) WEATHER_EVERY_MS else WEATHER_AGAIN_MS)
            if (route != null) now = drive.filterNotNull().first()
        }
    }

    private suspend fun look(way: FloodWay): Boolean {
        val found = find(listOf(way))?.firstOrNull() ?: return false
        state.update { it.copy(floods = found) }
        return true
    }

    /** Whether it is known that it no longer rains hard on [places] and no warning holds there. */
    private suspend fun isDryNow(places: List<FloodPlace>): Boolean {
        val line = places.flatMap { it.driven }.distinct()
        // One point makes no line to ask about.
        val asked = if (line.size > 1) line else places.flatMap { it.points }.distinct()
        // They are not met one after the other: any may be reached at once, or later on.
        return listOf(AT_ONCE_S, null).all { find(listOf(FloodWay(asked, it, 1.0)))?.firstOrNull()?.wet == false }
    }

    /** Whether there was an answer. A failure is silent: it is asked again soon. */
    private suspend fun lookAhead(
        route: LoadedRoute,
        remainingM: Double,
    ): Boolean {
        val part = route.partAhead(remainingM)
        if (part.line.size < 2) return true
        val found = find(listOf(FloodWay(part.line, part.seconds, part.lengthM)))?.firstOrNull() ?: return false
        val ahead = found.floods.ahead.map { FloodStretch(it.fromM + part.behindM, it.toM + part.behindM) }
        val floods = state.value.plan.floods
        // The way ahead may be dry because it goes around the rain, which is asked about where it was.
        val over = !found.wet && floods.isNotEmpty() && isDryNow(floods)
        val shown = WayFloods(route.line, found.floods.copy(ahead = ahead), found.byForecast, found.agencies, found.wet)
        state.update {
            // Once the rain is over a new way need not go around anything.
            it.copy(floods = shown, plan = if (over && it.plan.floods === floods) it.plan.copy(floods = emptyList()) else it.plan)
        }
        tell(ahead)
        told = true
        return true
    }
}

internal fun CoroutineScope.tellFloods(
    state: MutableStateFlow<UiState>,
    drive: Flow<DriveState?>,
    finder: FloodFinder,
    around: FloodCore,
    tell: (List<FloodStretch>) -> Unit,
) = launch { FloodWatch(state, drive, finder::on, tell, around).follow() }

internal fun floodCoreOf(
    dispatchers: DriveDispatchers,
    core: () -> Core?,
    clock: () -> ULong,
): FloodCore {
    val lane = CoreLane(dispatchers.core, dispatchers.compute, core)
    return FloodCore(
        due = { withContext(dispatchers.core) { core()?.floodsDue() } },
        take = { places, at ->
            lane.call {
                try {
                    it.setFloodsAround(places, at, clock())
                } catch (e: CoreException) {
                    Log.w(TAG, "The places that flood were refused (${e.javaClass.simpleName})")
                }
            }
        },
    )
}

internal fun floodFinderOf(
    files: File,
    dispatchers: DriveDispatchers,
    state: StateFlow<UiState>,
    wallClock: () -> Long,
    weather: RouteWeather,
    fetch: suspend (String) -> ByteArray?,
) = FloodFinder(
    weather,
    TileFiles(
        File(files, "floods"),
        dispatchers.io,
        fetch = { path -> fetch(BuildConfig.FLOOD_URL + path) },
        mayAsk = { state.value.preferences.onlineLookups },
        wallClock,
        tileName = FLOOD_TILE_NAME,
    ),
    { state.value.preferences },
    dispatchers.compute,
)
