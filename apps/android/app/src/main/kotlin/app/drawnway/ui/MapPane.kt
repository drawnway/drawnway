package app.drawnway.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.VehicleLook
import app.drawnway.core.DriveState
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.core.RoadMarks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.AttributionDialogManager
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val ROUTE_SOURCE = "dw-route"
internal const val ROUTE_LINE_LAYER = "dw-route-line"

/** How far down the map the vehicle sits while driving: more road ahead than behind. */
private const val VEHICLE_HEIGHT_FRACTION = 0.68f
private const val FIT_ANIMATION_MS = 600
private val VEHICLE_SIZE = 64.dp
private val FIT_PADDING = 64.dp
private const val CASING_WIDTH = 10f
private const val LINE_WIDTH = 6f

/**
 * The map with the route line and the vehicle. It draws what it is given and decides nothing.
 *
 * While driving the vehicle is not a marker on the map: it is drawn over it at a fixed point,
 * always heading up, and the map slides and turns underneath. A marker on the map would turn
 * at once while the camera is still catching up, and look like it is skidding.
 *
 * [drive] is collected here, not read by the caller, so a position every second moves the
 * camera and recomposes nothing. [computeDispatcher] runs the work on the route, which can
 * hold tens of thousands of points.
 */
@Composable
internal fun MapPane(
    styleUrl: String,
    line: List<Point>,
    along: List<Double>,
    drive: StateFlow<DriveState?>,
    look: VehicleLook,
    modifier: Modifier = Modifier,
    /** Told the part of the map on screen each time the map comes to rest. */
    onArea: (MapArea) -> Unit = {},
    /** The named places of the route file, drawn as dots. */
    places: List<Point> = emptyList(),
    /** A place to bring into view, and what a long press on the map does. */
    place: PlaceTarget = PlaceTarget(),
    /** The speed cameras and traffic lights beside the route. */
    marks: RoadMarks? = null,
    /** Where the picture of a hard junction ahead is written. Null when none is wanted. */
    junction: JunctionState? = null,
    /** Draw less to use less battery: fewer frames and a flat map. */
    saving: Boolean = false,
    follow: FollowChoice = FollowChoice(),
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val context = LocalContext.current
    val mapView =
        remember {
            MapLibre.getInstance(context)
            // The library's own button for the map sources is too small to hit. The credit does its job.
            MapView(context, MapLibreMapOptions.createFromAttributes(context).attributionEnabled(false)).apply { onCreate(null) }
        }
    MapLifecycle(mapView)
    LaunchedEffect(mapView, saving) { mapView.setMaximumFps(frameCap(saving)) }

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styled by remember { mutableStateOf<StyleFrom?>(null) }
    // A change from day to night starts the layers again in the same pass that asks for the new
    // style. The old one must be gone by then: the map throws when it is touched after that.
    val style = styled?.takeIf { it.url == styleUrl }?.style
    // A style with map tiles shows other people's data, and says whose it is.
    var credited by remember { mutableStateOf(false) }
    LaunchedEffect(mapView) {
        mapView.getMapAsync { ready ->
            // The map turns with the vehicle while driving, and the banner owns the top edge.
            ready.uiSettings.isCompassEnabled = false
            map = ready
        }
    }

    LaunchedEffect(map, styleUrl) {
        val ready = map ?: return@LaunchedEffect
        styled = null
        val loaded = loadDrivingStyle(styleUrl) { uri -> ready.awaitStyle(mapView, uri) } ?: return@LaunchedEffect
        credited = loaded.sources.isNotEmpty()
        addRouteLayers(loaded, context.resources.displayMetrics.density)
        styled = StyleFrom(styleUrl, loaded)
    }

    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    ReportArea(map, sizePx, onArea)
    Route(style, drive, line, along, computeDispatcher)
    JunctionQuery(style, drive, line to along, junction, computeDispatcher)
    Places(map, style, Marked(places, marks), place, drive)
    Buildings(style, drive, follow.buildings && !follow.flat, saving)

    // Following starts with the first position, so the route stays framed until then. Reading
    // the flow through a derived state recomposes only when the answer changes, not every fix.
    val driveState = drive.collectAsStateWithLifecycle()
    val following by remember(driveState) { derivedStateOf { driveState.value != null } }
    FitRoute(map, style, line, following, place.focus, computeDispatcher)

    val vehiclePx = with(LocalDensity.current) { VEHICLE_SIZE.roundToPx() }
    // Where the middle of the vehicle image lands, placed by the same rule as the image.
    val vehicleCenterPx = (sizePx.height - vehiclePx) * VEHICLE_HEIGHT_FRACTION + vehiclePx / 2f
    // Padding at the top moves the camera's focus down to that point.
    val focusPadding = (2 * vehicleCenterPx - sizePx.height).toInt().coerceAtLeast(0)

    // While following, a pan or turn by hand would slide the map from under the vehicle.
    LaunchedEffect(map, following) { map?.uiSettings?.setAllGesturesEnabled(!following) }

    // North at the top is a view from straight above: on a tilted map the road is drawn flatter
    // than its heading, and a vehicle turned to the heading would point off the road.
    FollowCamera(map.takeIf { style != null }, drive, focusPadding, saving || follow.northUp || follow.flat, follow)

    Box(modifier.onSizeChanged { sizePx = it }) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (credited) MapCredit(map, Modifier.align(Alignment.BottomEnd))

        if (following) {
            // With north at the top the map does not turn, so the vehicle does. Read where it is
            // drawn, so a new position turns the picture without building the screen again.
            val heading = remember(drive) { drive.map { headingOf(it) } }.collectAsStateWithLifecycle(0f)
            rememberVehicleBitmap(look, vehiclePx)?.let { picture ->
                Image(
                    bitmap = picture,
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(VEHICLE_SIZE)
                            .align(BiasAlignment(0f, 2 * VEHICLE_HEIGHT_FRACTION - 1))
                            .graphicsLayer { rotationZ = if (follow.northUp) heading.value else 0f },
                )
            }
        }
    }
}

/** A loaded style and the address it was asked for by. */
private class StyleFrom(
    val url: String,
    val style: Style,
)

/** Draws the route on the style once the line is ready, off the main thread. */
@Composable
private fun RouteLine(
    style: Style?,
    line: List<Point>,
    computeDispatcher: CoroutineDispatcher,
) {
    val geoJson by produceState<FeatureCollection?>(null, line, computeDispatcher) {
        value = withContext(computeDispatcher) { routeGeoJson(line) }
    }
    LaunchedEffect(style, geoJson) {
        val loaded = style ?: return@LaunchedEffect
        val ready = geoJson ?: return@LaunchedEffect
        loaded.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(ready)
    }
}

/**
 * Who the map data is from, always readable over the map. A touch lists every source of the
 * style with its link, in the library's own dialog, from a target large enough for a finger.
 */
@Composable
internal fun MapCredit(
    map: MapLibreMap?,
    modifier: Modifier = Modifier,
) {
    // Beside the panel the map reaches the bottom of the window, where the system draws.
    val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    val placed = if (LocalPanelBeside.current) modifier.windowInsetsPadding(bottom) else modifier
    val view = LocalView.current
    val sources = remember(map, view) { map?.let { AttributionDialogManager(view.context, it) } }
    // The dialog belongs to the screen it was opened on, and goes with it.
    DisposableEffect(sources) { onDispose { sources?.onStop() } }
    Box(
        contentAlignment = Alignment.BottomEnd,
        modifier =
            placed
                .sizeIn(minWidth = CREDIT_TARGET, minHeight = CREDIT_TARGET)
                .clickable(enabled = sources != null, onClickLabel = stringResource(R.string.map_sources), role = Role.Button) {
                    sources?.onClick(view)
                },
    ) {
        Text(
            stringResource(R.string.map_credit),
            style = MaterialTheme.typography.labelSmall,
            color = Navy,
            modifier =
                Modifier
                    .padding(4.dp)
                    .background(Color.White.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp),
        )
    }
}

private val CREDIT_TARGET = 48.dp

/**
 * Outside a trip the whole route is in view, flat and north up. This also undoes the tilt,
 * turn and offset of the driving camera when a trip ends.
 */
@Composable
private fun FitRoute(
    map: MapLibreMap?,
    style: Style?,
    line: List<Point>,
    following: Boolean,
    /** A place to look at when there is no line to frame, as after a trip straight to one. */
    focus: Point?,
    computeDispatcher: CoroutineDispatcher,
) {
    val bounds by produceState<LatLngBounds?>(null, line, computeDispatcher) {
        // Cleared first, so a new route with the same bounds as the last one is framed again.
        value = null
        value = withContext(computeDispatcher) { routeBounds(line) }
    }
    val fitPadding = with(LocalDensity.current) { FIT_PADDING.roundToPx() }
    LaunchedEffect(map, style, bounds, following, focus) {
        val ready = map ?: return@LaunchedEffect
        if (style == null || following) return@LaunchedEffect
        // Undone whatever is framed next: a trip to a place has no line, and its map must not
        // stay tilted, turned and off centre when it ends.
        val flat =
            CameraPosition
                .Builder(ready.cameraPosition)
                .padding(0.0, 0.0, 0.0, 0.0)
                .tilt(0.0)
                .bearing(0.0)
        val framed = bounds
        if (framed == null) {
            // With no line the place is what to look at. Moved there in this same step: a
            // move of its own, started a moment before, would be cut short by this one.
            if (focus != null) flat.target(LatLng(focus.lat, focus.lng)).zoom(maxOf(ready.cameraPosition.zoom, PLACE_ZOOM))
            ready.animateCamera(CameraUpdateFactory.newCameraPosition(flat.build()), PLACE_MOVE_MS)
            return@LaunchedEffect
        }
        ready.moveCamera(CameraUpdateFactory.newCameraPosition(flat.build()))
        val edges = intArrayOf(fitPadding, fitPadding, fitPadding, fitPadding)
        ready.getCameraForLatLngBounds(framed, edges, 0.0, 0.0)?.let { position ->
            ready.animateCamera(CameraUpdateFactory.newCameraPosition(position), FIT_ANIMATION_MS)
        }
    }
}

/** The route as a line, and over it the part already driven. */
@Composable
private fun Route(
    style: Style?,
    drive: StateFlow<DriveState?>,
    line: List<Point>,
    along: List<Double>,
    computeDispatcher: CoroutineDispatcher,
) {
    RouteLine(style, line, computeDispatcher)
    TraveledPart(style, drive, line, along, computeDispatcher)
}

/** How the driver wants the map to follow: which way is up and how close. */
@Immutable
data class FollowChoice(
    val northUp: Boolean = false,
    val closer: Double = 0.0,
    /** Buildings drawn with their height, where the map knows it. */
    val buildings: Boolean = false,
    /** Seen from straight above, with nothing raised. */
    val flat: Boolean = false,
)

/**
 * Moves the camera with each position, without recomposing anything. It waits for a [map] with
 * its style loaded: a move asked of a map still loading is dropped, and with no new position
 * after it, as on the way back from the small window with no signal, nothing would ask again.
 */
@Composable
private fun FollowCamera(
    map: MapLibreMap?,
    drive: StateFlow<DriveState?>,
    focusPadding: Int,
    flat: Boolean,
    choice: FollowChoice,
) {
    LaunchedEffect(map, drive, focusPadding, flat, choice) {
        val ready = map ?: return@LaunchedEffect
        var lastFixMs = 0L
        var seen: Point? = null
        var aimed: CameraAim? = null
        drive.filterNotNull().collect { state ->
            // The state also changes in ways that move nothing, as a new time left.
            val aim = cameraAim(state)
            if (aim == aimed) return@collect
            aimed = aim
            val view = followView(state.speedKph, flat, choice.closer)
            val nowMs = SystemClock.elapsedRealtime()
            val glide = glideMillis(nowMs - lastFixMs)
            // A move with no new position, as a pause, is not a fix: it must not shorten the
            // glide to the next one.
            if (state.position != seen) {
                seen = state.position
                lastFixMs = nowMs
            }
            val camera =
                CameraPosition
                    .Builder()
                    .target(LatLng(aim.lat, aim.lng))
                    .zoom(view.zoom)
                    .tilt(view.tilt)
                    .bearing(if (choice.northUp) 0.0 else aim.bearingDeg)
                    .padding(0.0, focusPadding.toDouble(), 0.0, 0.0)
                    .build()
            // Constant speed over the time between two positions: the map glides instead of
            // surging and stopping once per fix.
            ready.easeCamera(CameraUpdateFactory.newCameraPosition(camera), glide, false)
        }
    }
}

/** The points drawn on the map that are not the route: its named places and what stands beside it. */
private class Marked(
    val places: List<Point>,
    val beside: RoadMarks?,
)

/**
 * The named places of the file, or the one place being looked at. There are few of them, so
 * they are written where they are read.
 */
@Composable
private fun Places(
    map: MapLibreMap?,
    style: Style?,
    marked: Marked,
    target: PlaceTarget,
    drive: StateFlow<DriveState?>,
) {
    PlaceOnMap(map, style, target)
    ToPlaceLine(style, drive, target.toward)
    RoadMarksLayer(style, marked.beside)
    OtherRoutes(style, target.others)
    NearbyLayer(style, LocalNearbyPlaces.current)
    StopNumbersLayer(style, LocalStops.current)
    AvoidedMarksLayer(style, LocalAvoided.current)
    val places = marked.places
    LaunchedEffect(style, places) {
        val loaded = style ?: return@LaunchedEffect
        val features = places.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
        loaded.getSourceAs<GeoJsonSource>(PLACES_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

/** The line as one GeoJSON feature, or an empty collection while there is no line to draw. */
private fun routeGeoJson(line: List<Point>): FeatureCollection {
    if (line.size < 2) return FeatureCollection.fromFeatures(emptyList())
    val points = ArrayList<GeoPoint>(line.size)
    for (point in line) points.add(GeoPoint.fromLngLat(point.lng, point.lat))
    return FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points)))
}

/** The box around the line, or null when there is no line to frame. */
private fun routeBounds(line: List<Point>): LatLngBounds? {
    if (line.size < 2) return null
    val builder = LatLngBounds.Builder()
    for (point in line) builder.include(LatLng(point.lat, point.lng))
    return builder.build()
}

private fun addRouteLayers(
    style: Style,
    density: Float,
) {
    addRoadNumberImage(style, density)
    // Line metrics let the line be colored by how far along it a point is.
    style.addSource(GeoJsonSource(ROUTE_SOURCE, GeoJsonOptions().withLineMetrics(true)))
    style.addLayer(
        LineLayer("dw-route-casing", ROUTE_SOURCE).withProperties(
            PropertyFactory.lineColor(Navy.toArgb()),
            PropertyFactory.lineWidth(CASING_WIDTH),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addLayer(
        LineLayer(ROUTE_LINE_LAYER, ROUTE_SOURCE).withProperties(
            PropertyFactory.lineColor(RouteGreen.toArgb()),
            PropertyFactory.lineWidth(LINE_WIDTH),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    addNearLayer(style, LINE_WIDTH)
    addToPlaceLayer(style)
    style.addSource(GeoJsonSource(PLACES_SOURCE))
    style.addLayer(
        CircleLayer("dw-places", PLACES_SOURCE).withProperties(
            PropertyFactory.circleRadius(PLACE_RADIUS),
            PropertyFactory.circleColor(Color.White.toArgb()),
            PropertyFactory.circleStrokeColor(Navy.toArgb()),
            PropertyFactory.circleStrokeWidth(PLACE_STROKE),
        ),
    )
}

private const val PLACES_SOURCE = "dw-places"
private const val PLACE_RADIUS = 6f
private const val PLACE_STROKE = 3f

@Composable
internal fun MapLifecycle(mapView: MapView) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> mapView.onStart()
                    Lifecycle.Event.ON_RESUME -> mapView.onResume()
                    Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                    Lifecycle.Event.ON_STOP -> mapView.onStop()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            // Taken off a screen that is still shown, the map is wound down in order first.
            val state = lifecycle.currentState
            if (state.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (state.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }
}
