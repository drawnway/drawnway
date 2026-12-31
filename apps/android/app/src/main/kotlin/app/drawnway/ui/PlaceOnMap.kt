package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.Phase
import app.drawnway.UiState
import app.drawnway.blockedLines
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import app.drawnway.core.RouteProblem
import app.drawnway.otherLines
import app.drawnway.parkingArea
import app.drawnway.problemsOnMap
import app.drawnway.rehearsing
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

/** Close enough to see the streets around a place. A closer view is left as it is. */
internal const val PLACE_ZOOM = 15.0
internal const val PLACE_MOVE_MS = 600

/** Close enough to tell the ways out of a junction apart. */
private const val JUNCTION_ZOOM = 16.5

/** A place the map goes to, and what a long press on the map does. */
data class PlaceTarget(
    val focus: Point? = null,
    /** Which way is up when looking at it, in degrees from north. Null leaves the map as it is turned. */
    val focusBearing: Double? = null,
    /** Nothing is open: the map may go to where the driver is, as long as it was not moved. */
    val atRest: Boolean = false,
    /** Grows each time the driver asks to see where they are. */
    val locate: Int = 0,
    /**
     * Takes the place pressed and how many meters a finger covers on the map as it is zoomed.
     * Null while a long press should do nothing, as during a trip.
     */
    val onLongPress: ((Point, Double) -> Unit)? = null,
    /** What is framed in place of the route: the end of it and the car parks there. */
    val area: List<Point> = emptyList(),
    /** The place a trip heads straight for. A line is drawn from the vehicle to it. */
    val toward: Point? = null,
    /** The routes offered and not selected. */
    val others: List<List<Point>> = emptyList(),
    /** Ways through what the driver avoids, not to be driven as they are. */
    val blocked: List<List<Point>> = emptyList(),
    /** The stretches of the route a check found a car cannot follow. */
    val problems: List<RouteProblem> = emptyList(),
    /** A way through what the driver avoids is on the map, only to be looked at. */
    val looking: Boolean = false,
)

/** Half the width of a fingertip on the glass. */
private val FINGER = 24.dp
private const val TO_PLACE_SOURCE = "dw-to-place"
internal const val TO_PLACE_LAYER = "dw-to-place-line"
private const val TO_PLACE_WIDTH = 4f
private const val GLOBE = 360.0
private const val HALF_GLOBE = 180.0
private const val DASH = 1.5f

/** The straight line to a place: dashed, since it is a direction and not a way to drive. [paintRoute] colors it. */
internal fun addToPlaceLayer(style: Style) {
    style.addSource(GeoJsonSource(TO_PLACE_SOURCE))
    style.addUnderNames(
        LineLayer(TO_PLACE_LAYER, TO_PLACE_SOURCE).withProperties(
            PropertyFactory.lineWidth(TO_PLACE_WIDTH),
            PropertyFactory.lineDasharray(arrayOf(DASH, DASH)),
        ),
    )
}

/** Keeps the line from the vehicle to the place of the trip, and clears it with no such trip. */
@Composable
internal fun ToPlaceLine(
    style: Style?,
    drive: StateFlow<DriveState?>,
    place: Point?,
) {
    val screen = LocalLifecycleOwner.current
    LaunchedEffect(style, drive, place, screen) {
        val source = style?.getSourceAs<GeoJsonSource>(TO_PLACE_SOURCE) ?: return@LaunchedEffect
        if (place == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return@LaunchedEffect
        }
        screen.whileShown {
            drive.map { it?.position }.distinctUntilChanged().collect { from -> source.setGeoJson(toPlaceGeoJson(from, place)) }
        }
    }
}

/** The line from the vehicle to the place, or nothing before the vehicle is found. */
internal fun toPlaceGeoJson(
    from: Point?,
    place: Point,
): FeatureCollection {
    if (from == null || from == place) return FeatureCollection.fromFeatures(emptyList())
    // The short way round: across the line where east meets west, the place is written a
    // turn of the globe on, or the line would be drawn the long way over the whole map.
    val east =
        place.lng + (
            if (place.lng - from.lng > HALF_GLOBE) {
                -GLOBE
            } else if (from.lng - place.lng > HALF_GLOBE) {
                GLOBE
            } else {
                0.0
            }
        )
    val ends = listOf(GeoPoint.fromLngLat(from.lng, from.lat), GeoPoint.fromLngLat(east, place.lat))
    return FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(ends)))
}

/** Brings the place into view, and reports a long press as the point under the finger. */
@Composable
internal fun PlaceOnMap(
    map: MapLibreMap?,
    style: Style?,
    target: PlaceTarget,
) {
    RouteProblemsLayer(style, target.problems, small = target.looking)
    MapStart(map, style, target)
    val focus = target.focus
    // The style may be read again, by day or night, and the driver may have moved the map since.
    var shown by remember(map) { mutableStateOf<Pair<Point, Double?>?>(null) }
    LaunchedEffect(map, style, focus, target.focusBearing) {
        val wanted = focus?.let { it to target.focusBearing }
        if (wanted == null) shown = null
        if (wanted == null || wanted == shown) return@LaunchedEffect
        if (map == null || style == null) return@LaunchedEffect
        shown = wanted
        val zoom = maxOf(map.cameraPosition.zoom, PLACE_ZOOM)
        val (place, look) = wanted
        val at = CameraPosition.Builder().target(LatLng(place.lat, place.lng)).zoom(if (look == null) zoom else JUNCTION_ZOOM)
        if (look != null) at.bearing(look)
        map.animateCamera(CameraUpdateFactory.newCameraPosition(at.build()), PLACE_MOVE_MS)
    }
    val onLongPress = target.onLongPress
    val fingerPx = with(LocalDensity.current) { FINGER.toPx() }
    DisposableEffect(map, onLongPress) {
        val listener =
            MapLibreMap.OnMapLongClickListener { at ->
                val fingerM = map?.projection?.getMetersPerPixelAtLatitude(at.latitude)?.times(fingerPx) ?: 0.0
                onLongPress?.invoke(Point(at.latitude, at.longitude), fingerM)
                onLongPress != null
            }
        map?.addOnMapLongClickListener(listener)
        onDispose { map?.removeOnMapLongClickListener(listener) }
    }
}

/** What the map does about places: where it looks, what a long press does, where a trip heads. */
internal fun placeTarget(
    state: UiState,
    pin: (Point) -> Unit,
): PlaceTarget {
    val toward = state.route?.toPlace
    val driving = state.phase == Phase.Driving
    val nearby = state.nearby.of(state.route)
    val check = state.routeCheck.of(state.route)
    // A place picked from the lists wins over a problem tapped before the lists were opened.
    val junction = state.rehearsing()?.current
    val area = state.parkingArea()
    val listed = area.firstOrNull() ?: nearby.focus?.position
    val picked = (junction?.point ?: listed ?: check.focus?.at)?.takeUnless { driving }
    val target =
        PlaceTarget(
            focusBearing = junction?.headingDeg,
            problems = state.problemsOnMap(),
            looking = state.plan.lookedAt != null,
            // On the way there the camera follows the vehicle: a look at the place would take the
            // map away from the driver whenever the style is loaded again, as at nightfall.
            // With neither, the vehicle the tracker just found, on a screen with no route to frame.
            focus =
                picked ?: state.place?.point ?: toward.takeUnless { driving } ?: state.tracker.car
                    ?.point
                    ?.takeIf { state.phase == Phase.Idle },
            atRest = state.phase == Phase.Idle && state.route == null && state.place == null,
            onLongPress = pin.takeIf { state.phase == Phase.Idle }?.let { place -> { at, _ -> place(at) } },
            toward = toward.takeIf { driving },
            others = state.plan.otherLines(),
            blocked = state.plan.blockedLines(),
        )
    // With the car parks known they are framed together, and no single place is looked at.
    return if (area.size > 1) target.copy(area = area, focus = null) else target
}
