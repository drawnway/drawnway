package app.drawnway.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

private const val FIT_ANIMATION_MS = 600
private val FIT_PADDING = 64.dp

/** What the buttons over the map take from its top, so that no end of a route is under them. */
private val FIT_PADDING_TOP = 168.dp

/** The most of a low map the buttons over it may ask for. */
private const val TOP_SHARE = 0.45f

/** As close as a route or the car parks at its end are framed. */
private const val CLOSEST_FIT = 17.0

/**
 * Outside a trip the whole route is in view, flat and north up. This also undoes the tilt,
 * turn and offset of the driving camera when a trip ends.
 */
@Composable
internal fun FitRoute(
    map: MapLibreMap?,
    style: Style?,
    line: List<Point>,
    following: Boolean,
    /** A place to look at when there is no line to frame, as after a trip straight to one. */
    focus: Point?,
    /** The panel over the map grows and shrinks with what it has to say, and the map with it. */
    size: IntSize,
    coveredStart: Dp,
    under: UnderEdges,
    computeDispatcher: CoroutineDispatcher,
) {
    val bounds by produceState<LatLngBounds?>(null, line, computeDispatcher) {
        // Cleared first, so a new route with the same bounds as the last one is framed again.
        value = null
        value = withContext(computeDispatcher) { routeBounds(line) }
    }
    val margins = with(LocalDensity.current) { Margins(FIT_PADDING.roundToPx(), FIT_PADDING_TOP.roundToPx()) }
    val covered = sidesCovered(coveredStart, under.end)
    val below = with(LocalDensity.current) { under.bottom.roundToPx() }
    // Once moved by hand the map is the driver's, until there is something else to frame.
    var moved by remember(bounds, following, focus) { mutableStateOf(false) }
    DisposableEffect(map, bounds, following, focus) {
        val byHand =
            MapLibreMap.OnCameraMoveStartedListener { why ->
                if (why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) moved = true
            }
        map?.addOnCameraMoveStartedListener(byHand)
        onDispose { map?.removeOnCameraMoveStartedListener(byHand) }
    }
    LaunchedEffect(map, style, bounds, following, focus, size, covered, below) {
        val ready = map ?: return@LaunchedEffect
        if (style == null || following || moved) return@LaunchedEffect
        // A place looked at along the route has the map until it is let go. Then the route is framed again.
        if (focus != null && line.isNotEmpty()) return@LaunchedEffect
        val shown = bounds
        if (shown == null) ready.lookAt(focus, covered, below) else ready.frame(shown, fitEdges(size.height, margins, covered, below))
    }
}

/**
 * Undone whatever is framed next: a trip to a place has no line, and its map must not stay
 * tilted, turned and off centre when it ends.
 */
private fun MapLibreMap.flat(): CameraPosition.Builder =
    CameraPosition
        .Builder(cameraPosition)
        .padding(0.0, 0.0, 0.0, 0.0)
        .tilt(0.0)
        .bearing(0.0)

/**
 * With no line the place is what to look at, in the middle of what is seen of the map. Moved
 * there in this same step: a move of its own, started a moment before, would be cut short by this one.
 */
private fun MapLibreMap.lookAt(
    focus: Point?,
    covered: Pair<Int, Int>,
    below: Int,
) {
    val flat = flat()
    if (focus != null) {
        flat
            .target(LatLng(focus.lat, focus.lng))
            .zoom(maxOf(cameraPosition.zoom, PLACE_ZOOM))
            .padding(covered.first.toDouble(), 0.0, covered.second.toDouble(), below.toDouble())
    }
    animateCamera(CameraUpdateFactory.newCameraPosition(flat.build()), PLACE_MOVE_MS)
}

private fun MapLibreMap.frame(
    bounds: LatLngBounds,
    edges: IntArray,
) {
    moveCamera(CameraUpdateFactory.newCameraPosition(flat().build()))
    val found = getCameraForLatLngBounds(bounds, edges, 0.0, 0.0) ?: return
    // A car park at the very door would bring the map down to the paving.
    val position = if (found.zoom > CLOSEST_FIT) CameraPosition.Builder(found).zoom(CLOSEST_FIT).build() else found
    animateCamera(CameraUpdateFactory.newCameraPosition(position), FIT_ANIMATION_MS)
}

internal data class Margins(
    val side: Int,
    val top: Int,
)

/** What a framed route keeps clear of: left, top, right and bottom, in pixels. */
internal fun fitEdges(
    height: Int,
    margins: Margins,
    covered: Pair<Int, Int>,
    below: Int,
): IntArray {
    // On a low map, or one with much beneath something, the margins give way before the route does.
    val free = (height - below).coerceAtLeast(0)
    val top = margins.top.coerceAtMost((free * TOP_SHARE).toInt())
    val bottom = margins.side.coerceAtMost(free / 6)
    return intArrayOf(margins.side + covered.first, top, margins.side + covered.second, bottom + below)
}

/** What is drawn over the end and the lower edge of the map. */
@Immutable
data class UnderEdges(
    val end: Dp = 0.dp,
    val bottom: Dp = 0.dp,
)

internal fun Modifier.clearOf(
    under: UnderEdges,
    covered: Dp,
) = padding(end = under.end, bottom = covered + under.bottom)

/** The box around the line, or null when there is no line to frame. */
private fun routeBounds(line: List<Point>): LatLngBounds? {
    if (line.size < 2) return null
    val builder = LatLngBounds.Builder()
    for (point in line) builder.include(LatLng(point.lat, point.lng))
    return builder.build()
}
