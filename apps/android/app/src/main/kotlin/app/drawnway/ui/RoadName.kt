package app.drawnway.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.geojson.Feature
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/** Where the vector tiles keep the names of the roads. */
private const val NAMES_LAYER = "transportation_name"

/** Roads around the vehicle are read this far out, and again before it gets there: a read holds up the screen. */
private const val READ_WITHIN_M = 1_500.0
private const val READ_AGAIN_M = 1_000.0

/** With no roads found the map is read again no sooner than this: a tile may have come since. */
private const val READ_AGAIN_MS = 5_000L

/** The vehicle is on a road this near and at most this far from its direction. */
private const val ON_ROAD_M = 15.0
private const val SAME_WAY_DEG = 35.0

/** Of a road with two carriageways the map may name one only, and the vehicle is on the other. */
private const val OTHER_CARRIAGEWAY_M = 30.0

/** How much nearer another road has to be to take over from the one shown. */
private const val KEEP_M = 6.0
private const val HALF_TURN = 180.0

internal class NamedRoad(
    val name: String,
    val lines: List<List<Point>>,
)

/**
 * The name of the road under [at] for a vehicle heading [headingDeg], either way along it. The
 * name [shown] now is kept while its road is about as near as the best one, so that two roads
 * side by side do not take turns. A name a little farther is taken when it is the only one there,
 * as of the other carriageway. Null on a road with no name, and between roads.
 */
internal fun roadUnder(
    at: Point,
    headingDeg: Double,
    roads: List<NamedRoad>,
    shown: String?,
): String? {
    val around = roads.map { it to it.metersFrom(at, headingDeg) }.filter { it.second <= OTHER_CARRIAGEWAY_M }
    val under = around.filter { it.second <= ON_ROAD_M }
    return if (under.isEmpty()) {
        around.map { it.first.name }.distinct().singleOrNull()
    } else {
        under.minByOrNull { (road, meters) -> if (road.name == shown) meters - KEEP_M else meters }?.first?.name
    }
}

/** How far the road is, counting only where it runs the way the vehicle does. */
private fun NamedRoad.metersFrom(
    at: Point,
    headingDeg: Double,
): Double {
    var nearest = Double.POSITIVE_INFINITY
    for (line in lines) {
        for (index in 1 until line.size) {
            val meters = metersToStretch(at, line[index - 1], line[index])
            if (meters < nearest && sameWay(line[index - 1], line[index], headingDeg)) nearest = meters
        }
    }
    return nearest
}

private fun sameWay(
    from: Point,
    to: Point,
    headingDeg: Double,
): Boolean {
    val (east, north) = metersFrom(from, to)
    val apart = (atan2(east, north) * HALF_TURN / PI - headingDeg).mod(HALF_TURN)
    return minOf(apart, HALF_TURN - apart) <= SAME_WAY_DEG
}

/** Remembers where the names were last read, so that the map is not asked once per fix. */
internal class NameReads {
    private var at: Point? = null
    private var readMs = 0L

    fun isDue(
        now: Point,
        nowMs: Long,
        found: Boolean,
    ): Boolean {
        val (east, north) = metersFrom(at ?: return true, now)
        val left = maxOf(abs(east), abs(north)) >= READ_AGAIN_M
        return left || (!found && nowMs - readMs >= READ_AGAIN_MS)
    }

    fun read(
        now: Point,
        nowMs: Long,
    ) {
        at = now
        readMs = nowMs
    }
}

/**
 * The name of the road the vehicle is on, read from the tiles the map has, so also offline. The
 * core knows the names of the turns and not of the roads between them.
 */
@Composable
internal fun rememberRoadName(
    style: Style?,
    drive: StateFlow<DriveState?>,
    wanted: Boolean,
    computeDispatcher: CoroutineDispatcher,
): State<String?> {
    val name = remember { mutableStateOf<String?>(null) }
    val screen = LocalLifecycleOwner.current
    // A new mark keeps the name shown here: no other place in the app knows it.
    val seen by rememberUpdatedState(LocalOwnAlerts.current.actions.onRoad)
    LaunchedEffect(style, drive, wanted, screen, computeDispatcher) {
        name.value = null
        val loaded = style?.takeIf { wanted }
        if (loaded == null) {
            // With no names a mark must not take one read before.
            seen(null, drive.value?.position ?: Point(lat = 0.0, lng = 0.0))
            return@LaunchedEffect
        }
        val reads = NameReads()
        var roads = emptyList<NamedRoad>()
        screen.whileShown {
            drive.collect { state ->
                // A position the core is not sure of may be on the next street.
                if (state == null || !state.confident) {
                    name.value = null
                    state?.let { seen(null, it.position) }
                    return@collect
                }
                val nowMs = SystemClock.elapsedRealtime()
                // Roads around and none under the vehicle: this one has no name, and reading again gives none.
                if (reads.isDue(state.position, nowMs, found = roads.isNotEmpty())) {
                    // The map is read on the main thread, as it must be. The rest is done off it.
                    val features = loaded.featuresOf(NAMES_LAYER, Expression.has("name"))
                    roads = withContext(computeDispatcher) { namedRoads(features, state.position) }
                    reads.read(state.position, nowMs)
                }
                val shown = name.value
                name.value = withContext(computeDispatcher) { roadUnder(state.position, state.bearingDeg, roads, shown) }
                seen(name.value, state.position)
            }
        }
    }
    return name
}

private fun namedRoads(
    features: List<Feature>,
    around: Point,
): List<NamedRoad> {
    val box = boxAround(listOf(around), READ_WITHIN_M)
    return features.mapNotNull { feature ->
        val name = feature.getStringProperty("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val near = linesOf(feature).flatMap { line -> roadRuns(line.map { Point(lat = it.latitude(), lng = it.longitude()) }, box) }
        if (near.isEmpty()) null else NamedRoad(name, near)
    }
}

private val PILL_GAP = 4.dp
private val PILL_PADDING = 4.dp
private val PILL_MAX_WIDTH = 280.dp

/** A name cut shorter than this tells nothing. */
private val LEAST_NAME = 110.dp

/** What a round button at each side of the map takes, with the gap to it. */
private val BUTTON_ROOM = 60.dp

/** The credit of the map stands at the bottom edge, one line in a small box. The pill keeps above it. */
private val CREDIT_BOX = 10.dp
private val CREDIT_LINE = 16.sp
private val NAME_SIZE = 16.sp
private val NAME_LINE = 22.sp

/** The room under the vehicle that the name and the credit of the map take, in pixels. */
internal fun Density.roomForName(): Int = (PILL_GAP + PILL_PADDING * 2 + NAME_LINE.toDp() + CREDIT_BOX + CREDIT_LINE.toDp()).roundToPx()

/**
 * The name of the road, small and right under the vehicle, in the middle of the free map. It
 * takes no touch, and a screen reader skips it: it would speak at every corner.
 */
@Composable
internal fun RoadNamePill(
    name: State<String?>,
    frame: CameraFrame,
    mapSize: IntSize,
    vehiclePx: Int,
    modifier: Modifier = Modifier,
) {
    val text = name.value ?: return
    val hud = LocalHudColors.current
    Box(modifier.fillMaxSize().clearAndSetSemantics { }) {
        Text(
            text = text,
            color = hud.onSurface,
            fontSize = NAME_SIZE,
            lineHeight = NAME_LINE,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .layout { measurable, constraints ->
                        val free = mapSize.width - frame.left - frame.right - 2 * (MAP_MARGIN + BUTTON_ROOM).roundToPx()
                        val widest = free.coerceIn(0, PILL_MAX_WIDTH.roundToPx())
                        val pill = measurable.measure(Constraints(maxWidth = widest))
                        val vehicle = frame.vehicleAt(mapSize)
                        val low = mapSize.height < LOW_MAP_DP.dp.roundToPx()
                        val cut = widest < minOf(LEAST_NAME.roundToPx(), measurable.maxIntrinsicWidth(constraints.maxHeight))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            if (low || cut) return@layout
                            // Placed by the map, which is not mirrored for a language read from the right.
                            pill.place(vehicle.x - pill.width / 2, vehicle.y + vehiclePx / 2 + PILL_GAP.roundToPx())
                        }
                    }.background(hud.surface, RoundedCornerShape(percent = 50))
                    .padding(horizontal = 12.dp, vertical = PILL_PADDING),
        )
    }
}
