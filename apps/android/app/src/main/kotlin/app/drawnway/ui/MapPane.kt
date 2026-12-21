package app.drawnway.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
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
private const val ROUTE_LINE_LAYER = "dw-route-line"

/** The traveled share moves in steps of a thousandth of the route, so the line is not restyled for less. */
private const val SHARE_STEPS = 1000f

/** How far down the map the vehicle sits while driving: more road ahead than behind. */
private const val VEHICLE_HEIGHT_FRACTION = 0.68f
private const val FIX_INTERVAL_MS = 1_000
private const val FOLLOW_ZOOM = 16.5
private const val FOLLOW_TILT = 50.0
private const val FIT_ANIMATION_MS = 600
private val VEHICLE_SIZE = 84.dp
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
fun MapPane(
    styleUrl: String,
    line: List<Point>,
    lengthMeters: Double,
    drive: StateFlow<DriveState?>,
    shape: VehicleShape,
    color: VehicleColor,
    modifier: Modifier = Modifier,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val context = LocalContext.current
    val mapView =
        remember {
            MapLibre.getInstance(context)
            MapView(context).apply { onCreate(null) }
        }
    MapLifecycle(mapView)

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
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
        style = null
        val loaded = loadDrivingStyle(styleUrl) { uri -> ready.awaitStyle(mapView, uri) } ?: return@LaunchedEffect
        credited = loaded.sources.isNotEmpty()
        addRouteLayers(loaded)
        style = loaded
    }

    RouteLine(style, line, computeDispatcher)
    TraveledPart(style, drive, lengthMeters)

    // Following starts with the first position, so the route stays framed until then. Reading
    // the flow through a derived state recomposes only when the answer changes, not every fix.
    val driveState = drive.collectAsStateWithLifecycle()
    val following by remember(driveState) { derivedStateOf { driveState.value != null } }
    FitRoute(map, style, line, following, computeDispatcher)

    var heightPx by remember { mutableIntStateOf(0) }
    val vehiclePx = with(LocalDensity.current) { VEHICLE_SIZE.roundToPx() }
    // Where the middle of the vehicle image lands, placed by the same rule as the image.
    val vehicleCenterPx = (heightPx - vehiclePx) * VEHICLE_HEIGHT_FRACTION + vehiclePx / 2f
    // Padding at the top moves the camera's focus down to that point.
    val focusPadding = (2 * vehicleCenterPx - heightPx).toInt().coerceAtLeast(0)

    // While following, a pan or turn by hand would slide the map from under the vehicle.
    LaunchedEffect(map, following) {
        map?.uiSettings?.setAllGesturesEnabled(!following)
    }

    FollowCamera(map, drive, focusPadding)

    Box(modifier.onSizeChanged { heightPx = it.height }) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (credited) MapCredit(Modifier.align(Alignment.BottomEnd))

        if (following) {
            rememberVehicleBitmap(shape, color, vehiclePx)?.let { picture ->
                Image(
                    bitmap = picture,
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(VEHICLE_SIZE)
                            .align(BiasAlignment(0f, 2 * VEHICLE_HEIGHT_FRACTION - 1)),
                )
            }
        }
    }
}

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

/** Grays the part of the line already driven, so what is left stands out. */
@Composable
private fun TraveledPart(
    style: Style?,
    drive: StateFlow<DriveState?>,
    lengthMeters: Double,
) {
    LaunchedEffect(style, drive, lengthMeters) {
        val layer = style?.getLayerAs<LineLayer>(ROUTE_LINE_LAYER) ?: return@LaunchedEffect
        drive.map { traveledShare(it?.remainingM, lengthMeters) }.distinctUntilChanged().collect { share ->
            layer.setProperties(
                PropertyFactory.lineGradient(
                    Expression.step(
                        Expression.lineProgress(),
                        Expression.color(TraveledGray.toArgb()),
                        Expression.stop(share, Expression.color(RouteGreen.toArgb())),
                    ),
                ),
            )
        }
    }
}

/** The share of the route behind the vehicle, from 0 to 1. Zero outside a trip. */
internal fun traveledShare(
    remainingMeters: Double?,
    lengthMeters: Double,
): Float {
    if (remainingMeters == null || !remainingMeters.isFinite() || !(lengthMeters > 0.0)) return 0f
    val share = (1.0 - remainingMeters / lengthMeters).coerceIn(0.0, 1.0)
    return Math.round(share * SHARE_STEPS) / SHARE_STEPS
}

/** Who the map data is from, always readable over the map. */
@Composable
private fun MapCredit(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.map_credit),
        style = MaterialTheme.typography.labelSmall,
        color = Navy,
        modifier = modifier.padding(4.dp).background(Color.White.copy(alpha = 0.7f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
    )
}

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
    computeDispatcher: CoroutineDispatcher,
) {
    val bounds by produceState<LatLngBounds?>(null, line, computeDispatcher) {
        // Cleared first, so a new route with the same bounds as the last one is framed again.
        value = null
        value = withContext(computeDispatcher) { routeBounds(line) }
    }
    val fitPadding = with(LocalDensity.current) { FIT_PADDING.roundToPx() }
    LaunchedEffect(map, style, bounds, following) {
        val ready = map ?: return@LaunchedEffect
        val framed = bounds ?: return@LaunchedEffect
        if (style == null || following) return@LaunchedEffect
        val edges = intArrayOf(fitPadding, fitPadding, fitPadding, fitPadding)
        ready.moveCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder(ready.cameraPosition).padding(0.0, 0.0, 0.0, 0.0).build(),
            ),
        )
        ready.getCameraForLatLngBounds(framed, edges, 0.0, 0.0)?.let { position ->
            ready.animateCamera(CameraUpdateFactory.newCameraPosition(position), FIT_ANIMATION_MS)
        }
    }
}

/** Moves the camera with each position, without recomposing anything. */
@Composable
private fun FollowCamera(
    map: MapLibreMap?,
    drive: StateFlow<DriveState?>,
    focusPadding: Int,
) {
    LaunchedEffect(map, drive, focusPadding) {
        val ready = map ?: return@LaunchedEffect
        drive.filterNotNull().collect { state ->
            val camera =
                CameraPosition
                    .Builder()
                    .target(LatLng(state.position.lat, state.position.lng))
                    .zoom(FOLLOW_ZOOM)
                    .tilt(FOLLOW_TILT)
                    .bearing(state.bearingDeg)
                    .padding(0.0, focusPadding.toDouble(), 0.0, 0.0)
                    .build()
            // Constant speed over the time between two positions: the map glides instead of
            // surging and stopping once per second.
            ready.easeCamera(CameraUpdateFactory.newCameraPosition(camera), FIX_INTERVAL_MS, false)
        }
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

private fun addRouteLayers(style: Style) {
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
}

@Composable
private fun MapLifecycle(mapView: MapView) {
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
            mapView.onDestroy()
        }
    }
}
