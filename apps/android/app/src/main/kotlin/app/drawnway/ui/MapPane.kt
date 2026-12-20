package app.drawnway.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val ROUTE_SOURCE = "dw-route"
/** How far down the map the vehicle sits while driving: more road ahead than behind. */
private const val VEHICLE_HEIGHT_FRACTION = 0.68f
private const val FIX_INTERVAL_MS = 1_000
private const val FOLLOW_ZOOM = 16.5
private const val FOLLOW_TILT = 50.0
private val VEHICLE_SIZE = 84.dp

/**
 * The map with the route line and the vehicle. It draws what it is given and decides nothing.
 *
 * While driving the vehicle is not a marker on the map: it is drawn over it at a fixed point,
 * always heading up, and the map slides and turns underneath. A marker on the map would turn
 * at once while the camera is still catching up, and look like it is skidding.
 */
@Composable
fun MapPane(
    styleUrl: String,
    line: List<Point>,
    drive: DriveState?,
    shape: VehicleShape,
    color: VehicleColor,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    MapLifecycle(mapView)

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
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
        ready.setStyle(Style.Builder().fromUri(styleUrl)) { loaded ->
            addRouteLayers(loaded)
            style = loaded
        }
    }

    val fitPadding = with(LocalDensity.current) { 64.dp.roundToPx() }
    LaunchedEffect(style, line) {
        val loaded = style ?: return@LaunchedEffect
        val source = loaded.getSourceAs<GeoJsonSource>(ROUTE_SOURCE) ?: return@LaunchedEffect
        if (line.size < 2) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        } else {
            source.setGeoJson(LineString.fromLngLats(line.map { GeoPoint.fromLngLat(it.lng, it.lat) }))
        }
    }

    // Outside a trip the whole route is in view, flat and north up. This also undoes the tilt,
    // turn and offset of the driving camera when a trip ends.
    val following = drive != null
    LaunchedEffect(map, style, line, following) {
        val ready = map ?: return@LaunchedEffect
        if (style == null || following || line.size < 2) return@LaunchedEffect
        val bounds = LatLngBounds.Builder().includes(line.map { LatLng(it.lat, it.lng) }).build()
        val edges = intArrayOf(fitPadding, fitPadding, fitPadding, fitPadding)
        ready.moveCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder(ready.cameraPosition).padding(0.0, 0.0, 0.0, 0.0).build(),
            ),
        )
        ready.getCameraForLatLngBounds(bounds, edges, 0.0, 0.0)?.let { framed ->
            ready.animateCamera(CameraUpdateFactory.newCameraPosition(framed), 600)
        }
    }

    BoxWithConstraints(modifier) {
        val heightPx = constraints.maxHeight
        val vehiclePx = with(LocalDensity.current) { VEHICLE_SIZE.roundToPx() }
        // Where the middle of the vehicle image lands, placed by the same rule as the image.
        val vehicleCenterPx = (heightPx - vehiclePx) * VEHICLE_HEIGHT_FRACTION + vehiclePx / 2f
        // Padding at the top moves the camera's focus down to that point.
        val focusPadding = (2 * vehicleCenterPx - heightPx).toInt().coerceAtLeast(0)

        // While following, a pan or turn by hand would slide the map from under the vehicle.
        LaunchedEffect(map, following) {
            map?.uiSettings?.setAllGesturesEnabled(!following)
        }

        LaunchedEffect(map, drive, focusPadding) {
            val ready = map ?: return@LaunchedEffect
            val state = drive ?: return@LaunchedEffect
            val camera = CameraPosition.Builder()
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

        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        if (drive != null) {
            val picture = remember(shape, color, vehiclePx) { renderVehicle(shape, color, vehiclePx).asImageBitmap() }
            Image(
                bitmap = picture,
                contentDescription = null,
                modifier = Modifier
                    .size(VEHICLE_SIZE)
                    .align(BiasAlignment(0f, 2 * VEHICLE_HEIGHT_FRACTION - 1)),
            )
        }
    }
}

private fun addRouteLayers(style: Style) {
    style.addSource(GeoJsonSource(ROUTE_SOURCE))
    style.addLayer(
        LineLayer("dw-route-casing", ROUTE_SOURCE).withProperties(
            PropertyFactory.lineColor("#0F1B2D"),
            PropertyFactory.lineWidth(10f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addLayer(
        LineLayer("dw-route-line", ROUTE_SOURCE).withProperties(
            PropertyFactory.lineColor("#22C55E"),
            PropertyFactory.lineWidth(6f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
}

@Composable
private fun MapLifecycle(mapView: MapView) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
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
