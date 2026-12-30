package app.drawnway

import android.util.Log
import app.drawnway.core.Battery
import app.drawnway.core.ChargePlan
import app.drawnway.core.ChargerNeeds
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import app.drawnway.core.chargePlan
import app.drawnway.core.chargersQuery
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val TAG = "ElectricCar"
internal const val USUAL_PERCENT = 80

/** The answer of a service about one line. */
data class OfLine<T>(
    val line: List<Point>,
    val value: T,
) {
    /** The value, when it is about [shown]. */
    fun of(shown: List<Point>): T? = value.takeIf { line == shown }
}

/** The heights last asked for, kept so that what shows them and what counts them ask once. */
class KeptHeights(
    private val service: suspend (List<Point>) -> RouteHeights? = { null },
) {
    private val held = MutableStateFlow<OfLine<RouteHeights>?>(null)
    val last: StateFlow<OfLine<RouteHeights>?> = held.asStateFlow()

    suspend fun ask(line: List<Point>): RouteHeights? = held.value?.of(line) ?: service(line)?.also { held.value = OfLine(line, it) }
}

/** What is known of a route beside its line, for the range. */
class ChargeGround(
    /** The chargers beside it, as the map service answered. */
    val answer: ByteArray? = null,
    val heights: RouteHeights? = null,
    /** The road data kept of it, which has the speed limits. */
    val roads: ByteArray? = null,
)

/** What the range of an electric car on a route is told with. */
class ChargeActions(
    /** Asks the map service for the chargers beside a route, at a tap. Null with no answer. */
    private val service: suspend (List<Point>) -> ByteArray? = { null },
    /** Where to charge. Null when it cannot be told. */
    val plan: suspend (List<Point>, Battery, ChargerNeeds, ChargeGround) -> ChargePlan? = { _, _, _, _ -> null },
    val heights: KeptHeights = KeptHeights(),
    /** The road data of the open route, when any is kept. */
    val roads: StateFlow<KnownRoads?> = MutableStateFlow(null),
    startPercent: Int = USUAL_PERCENT,
) {
    private val found = MutableStateFlow<OfLine<ByteArray>?>(null)

    /** The chargers last answered. */
    val answers: StateFlow<OfLine<ByteArray>?> = found.asStateFlow()

    /** The charge the car has: as the driver said before leaving, then as it is used on the way. */
    val percent = MutableStateFlow(startPercent)

    suspend fun chargers(line: List<Point>): ByteArray? = service(line)?.also { found.value = OfLine(line, it) }

    fun ground(line: List<Point>): ChargeGround = ChargeGround(found.value?.of(line), heights.last.value?.of(line), roads.value?.kept)
}

internal fun chargeActions(
    ask: suspend (String) -> ByteArray?,
    compute: CoroutineDispatcher,
    heights: KeptHeights,
    roads: StateFlow<KnownRoads?>,
    startPercent: Int,
): ChargeActions {
    val orNull: suspend (() -> Any?) -> Any? = { read ->
        withContext(compute) {
            try {
                read()
            } catch (e: CoreException) {
                Log.w(TAG, "No range can be told (${e.javaClass.simpleName})")
                null
            }
        }
    }
    return ChargeActions(
        service = { line -> (orNull { chargersQuery(line) } as String?)?.let { ask(it) } },
        plan = { line, battery, needs, ground ->
            orNull { chargePlan(line, battery, needs, ground.answer, ground.heights, ground.roads) } as ChargePlan?
        },
        heights = heights,
        roads = roads,
        startPercent = startPercent,
    )
}

/** The same, asked of the route service in use. [roads] is what the phone keeps of the roads of the route. */
internal fun chargesOf(
    service: RoadService,
    compute: CoroutineDispatcher,
    roads: StateFlow<KnownRoads?>,
    startPercent: Int?,
): ChargeActions {
    val heights = KeptHeights(lineHeights(service, compute))
    return chargeActions({ query -> service.beside(query, byTap = true).bytes }, compute, heights, roads, startPercent ?: USUAL_PERCENT)
}
