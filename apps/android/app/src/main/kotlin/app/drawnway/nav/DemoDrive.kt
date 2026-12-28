package app.drawnway.nav

import app.drawnway.Preferences
import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import app.drawnway.core.RoadLimit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

private const val DEMO_SPEED_MPS = 16.7

/** Slow, and still a vehicle that moves. */
private const val LEAST_SPEED_MPS = 0.5
private const val KPH_PER_MPS = 3.6

/** Under the limit by this much: the core takes a warning back only when the speed is 3 km/h below where it began. */
private const val UNDER_LIMIT_KPH = 3.5
private const val DEMO_INTERVAL_MS = 1_000L
private const val DEMO_ACCURACY_M = 5.0
private const val METERS_PER_DEGREE = 111_320.0
private const val FULL_TURN = 360.0
private const val HALF_TURN = 180.0

/** A place on the line with the way the vehicle points there. */
internal data class DemoPosition(
    val point: Point,
    val bearingDeg: Double,
)

/**
 * Drives a route by itself, one position per second and never over the limit, so the app can be
 * tried with no trip to make. The positions take the place of the GPS for that trip.
 */
internal class DemoDrive(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val clock: () -> ULong,
) {
    private var running: Job? = null
    private val paused = MutableStateFlow(false)

    /** Starts along [line]. False when the line is too short to drive. */
    fun start(
        line: List<Point>,
        /** The limit where the vehicle is, in km/h. Null where none is known. */
        limitKph: () -> Int?,
        onFix: (LocationFix) -> Unit,
    ): Boolean {
        stop()
        if (line.size < 2) return false
        paused.value = false
        running =
            scope.launch(dispatcher) {
                var speed = demoSpeedMps(limitKph())
                for (position in demoPositions(line) { speed * DEMO_INTERVAL_MS / MILLIS_PER_SECOND }) {
                    // A paused trip takes no position, so the drive waits where it is.
                    paused.first { !it }
                    speed = demoSpeedMps(limitKph())
                    onFix(
                        LocationFix(
                            lat = position.point.lat,
                            lng = position.point.lng,
                            accuracyM = DEMO_ACCURACY_M,
                            speedMps = speed,
                            bearingDeg = position.bearingDeg,
                            timeMs = clock(),
                        ),
                    )
                    delay(DEMO_INTERVAL_MS)
                }
            }
        return true
    }

    /** Holds the drive where it is, or lets it go on. */
    fun pause(on: Boolean) {
        paused.value = on
    }

    fun stop() {
        running?.cancel()
        running = null
    }
}

private const val MILLIS_PER_SECOND = 1_000.0

/** The lower of the limit of the road and the speed the driver asked to be warned above. */
internal fun Preferences.lowestLimit(road: RoadLimit?): Int? = listOfNotNull(road?.kph?.toInt(), speedAlertKph).minOrNull()

/** The speed of the demo under a limit of [limitKph]. */
internal fun demoSpeedMps(limitKph: Int?): Double =
    if (limitKph == null) {
        DEMO_SPEED_MPS
    } else {
        // Where that would leave next to nothing, half the limit.
        (max(limitKph - UNDER_LIMIT_KPH, limitKph / 2.0) / KPH_PER_MPS).coerceIn(LEAST_SPEED_MPS, DEMO_SPEED_MPS)
    }

/** Places along [line], from its first point to its last. [stepMeters] is asked before each how far on it is. */
internal fun demoPositions(
    line: List<Point>,
    stepMeters: () -> Double,
): Sequence<DemoPosition> =
    sequence {
        if (line.size < 2 || !(stepMeters() > 0.0)) return@sequence
        // How far into the current stretch the next position is.
        var into = 0.0
        var bearing = 0.0
        for (index in 1 until line.size) {
            val from = line[index - 1]
            val to = line[index]
            val east = wrapDegrees(to.lng - from.lng) * cos(Math.toRadians((from.lat + to.lat) / 2)) * METERS_PER_DEGREE
            val north = (to.lat - from.lat) * METERS_PER_DEGREE
            val length = hypot(east, north)
            if (length > 0.0) bearing = (Math.toDegrees(atan2(east, north)) + FULL_TURN) % FULL_TURN
            while (into <= length && length > 0.0) {
                val share = into / length
                yield(
                    DemoPosition(
                        Point(from.lat + (to.lat - from.lat) * share, wrapDegrees(from.lng + wrapDegrees(to.lng - from.lng) * share)),
                        bearing,
                    ),
                )
                into += stepMeters()
            }
            into -= length
        }
        // The last step rarely lands on the end, and the trip ends there.
        yield(DemoPosition(line.last(), bearing))
    }

/** A longitude, or a difference of two, brought into -180 to 180. */
private fun wrapDegrees(degrees: Double): Double = ((degrees + HALF_TURN) % FULL_TURN + FULL_TURN) % FULL_TURN - HALF_TURN
