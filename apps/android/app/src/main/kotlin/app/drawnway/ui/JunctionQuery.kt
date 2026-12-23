package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import app.drawnway.core.Sign
import app.drawnway.core.junctionIsHard
import app.drawnway.core.junctionShowDistanceM
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import kotlin.math.abs
import org.maplibre.geojson.Point as GeoPoint

/** The names of the driving styles for the vector tiles and their roads. */
private const val BASEMAP = "basemap"
private const val ROADS_LAYER = "transportation"

/** Roads a car turns into. Service ways and paths would make every driveway a junction. */
private val DRIVABLE = listOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor")

private val IS_DRIVABLE: Expression =
    Expression.any(*DRIVABLE.map { Expression.eq(Expression.get("class"), Expression.literal(it)) }.toTypedArray())

private val MINOR = setOf("tertiary", "minor")

/** The core refuses more than this, so more is not worth carrying. */
private const val MAX_ROADS = 600

/** With no picture yet, the map is asked again this much closer to the turn: tiles may have come since. */
private const val LOOK_AGAIN_M = 50.0

/** Two readings of where the turn is that differ by less than this are the same turn. */
private const val SAME_TURN_M = 2.0

/** The next turn, as far along the route and as far ahead. */
internal class TurnAhead(
    val alongM: Double,
    val distanceM: Double,
    val roundabout: Boolean,
    /** Whether the core knows it for one where a wrong road is easily taken. Null when it does not know. */
    val tricky: Boolean? = null,
)

/** The turn a picture may be shown for: on the route, near enough for this speed, and not the start or the end. */
internal fun turnAhead(
    state: DriveState?,
    lengthM: Double,
    showWithinM: (speedKph: Double) -> Double,
): TurnAhead? {
    val next = state?.takeUnless { it.offRoute }?.next ?: return null
    val plain = next.sign == Sign.ARRIVE || next.sign == Sign.STOP || next.sign == Sign.DEPART
    if (plain || next.distanceM > showWithinM(state.speedKph)) return null
    val roundabout = next.sign == Sign.ROUNDABOUT
    // The roads told by the map service do not say how a roundabout looks.
    val tricky = next.tricky.takeUnless { roundabout }
    return TurnAhead(lengthM - state.remainingM + next.distanceM, next.distanceM, roundabout, tricky)
}

/** Remembers which turn was looked at, so the map is asked a few times for a turn and not once per fix. */
internal class JunctionLooks {
    private var turnM = Double.NEGATIVE_INFINITY
    private var nextLookM = 0.0
    private var tricky: Boolean? = null

    /** Whether [turn] is one not seen before. What was shown is then out of date. */
    fun isNew(turn: TurnAhead): Boolean = abs(turn.alongM - turnM) >= SAME_TURN_M

    /** The core can come to know the junction while the turn is ahead: what was shown is then judged again. */
    fun isDue(turn: TurnAhead): Boolean = isNew(turn) || turn.tricky != tricky || turn.distanceM <= nextLookM

    fun looked(
        turn: TurnAhead,
        found: Boolean,
    ) {
        turnM = turn.alongM
        tricky = turn.tricky
        nextLookM = if (found) Double.NEGATIVE_INFINITY else turn.distanceM - LOOK_AGAIN_M
    }
}

/**
 * Asks the map for the roads around the next turn and the core for the picture of it, into
 * [junction]. It works from the tiles the map has, so also offline and on a drawn route. The
 * flow is collected here and recomposes nothing.
 */
@Composable
internal fun JunctionQuery(
    style: Style?,
    drive: StateFlow<DriveState?>,
    route: Pair<List<Point>, List<Double>>,
    junction: JunctionState?,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val (line, along) = route
    LaunchedEffect(style, drive, line, along, junction) {
        val target = junction ?: return@LaunchedEffect
        target.view = null
        val loaded = style ?: return@LaunchedEffect
        val length = along.lastOrNull() ?: return@LaunchedEffect
        val looks = JunctionLooks()
        drive.collect { state ->
            val turn = turnAhead(state, length, ::junctionShowDistanceM)
            // Passed, or not near any: the picture goes at once.
            if (turn == null || looks.isNew(turn)) target.view = null
            if (turn == null || !looks.isDue(turn)) return@collect
            if (turn.tricky == false) {
                target.view = null
                return@collect looks.looked(turn, found = true)
            }
            val window = routeWindow(line, along, turn.alongM) ?: return@collect
            // The map is read on the main thread, as it must be. The rest is done off it.
            val features = roadFeatures(loaded)
            val view = withContext(computeDispatcher) { pictureOf(window, mapRoads(features, window.line), turn) }
            looks.looked(turn, view != null)
            target.view = view
        }
    }
}

/** Null for a plain junction, and with no roads to show: the route alone says nothing the map does not. */
private fun pictureOf(
    window: RouteWindow,
    roads: List<MapRoad>,
    turn: TurnAhead,
): JunctionPicture? {
    if (roads.isEmpty()) return null
    val hard = turn.tricky ?: junctionIsHard(window.line, window.atM, roads.map { it.line }, turn.roundabout)
    return if (hard) junctionPicture(window, roads) else null
}

private fun roadFeatures(style: Style): List<Feature> =
    style.getSourceAs<VectorSource>(BASEMAP)?.querySourceFeatures(arrayOf(ROADS_LAYER), IS_DRIVABLE).orEmpty()

private fun mapRoads(
    features: List<Feature>,
    around: List<Point>,
): List<MapRoad> {
    val box = boxAround(around)
    return features
        .asSequence()
        .flatMap { feature ->
            val major = feature.getStringProperty("class") !in MINOR && !feature.isRamp()
            lines(feature)
                .flatMap { line -> roadRuns(line.map { Point(lat = it.latitude(), lng = it.longitude()) }, box) }
                .map { MapRoad(it, major, feature.level()) }
        }.take(MAX_ROADS)
        .toList()
}

private fun Feature.isRamp(): Boolean = hasNonNullValueForProperty("ramp") && getNumberProperty("ramp").toInt() == 1

/** How far above the ground the road is, so that a bridge is drawn over what it crosses. */
private fun Feature.level(): Int =
    when {
        hasNonNullValueForProperty("layer") -> getNumberProperty("layer").toInt()
        !hasNonNullValueForProperty("brunnel") -> 0
        getStringProperty("brunnel") == "bridge" -> 1
        getStringProperty("brunnel") == "tunnel" -> -1
        else -> 0
    }

private fun lines(feature: Feature): List<List<GeoPoint>> =
    when (val geometry = feature.geometry()) {
        is LineString -> listOf(geometry.coordinates())
        is MultiLineString -> geometry.coordinates()
        else -> emptyList()
    }
