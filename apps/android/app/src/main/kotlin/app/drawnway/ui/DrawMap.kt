package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.drawnway.Drawing
import app.drawnway.Trace
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.legLine
import app.drawnway.line
import app.drawnway.nav.herePoint
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

internal const val LINE_SOURCE = "dw-draw-line"
internal const val POINTS_SOURCE = "dw-draw-points"
private const val LOCKED_SOURCE = "dw-draw-locked"
private const val STOPS_SOURCE = "dw-draw-stops"
private const val PICKED_SOURCE = "dw-draw-picked"
private const val POINT_RADIUS = 8f
private const val STOP_RADIUS = 10f
private const val PICKED_RADIUS = 12f
private const val LOCKED_WIDTH = 3f
private const val POINT_STROKE = 3f
private const val START_ZOOM = 15.0

/** The part of the map left free around a line shown whole. */
private const val EDGE = 0.15f

/** A view wider than this, in degrees, says nothing of where the driver means to draw. */
private const val NEAR_DEG = 2.0

/** The map under a drawing: a tap adds a point, a point is dragged, and the line is held and pulled. */
@Composable
internal fun DrawMap(
    styleUrl: String,
    drawing: Drawing,
    startArea: () -> MapArea?,
    gestures: DrawGestures,
    /** Whether a finger draws the line itself, and the map stays still. */
    byHand: Boolean,
    onMap: (MapLibreMap) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val mapView = rememberMapView(context)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    LaunchedEffect(mapView) {
        mapView.getMapAsync { ready ->
            ready.uiSettings.isCompassEnabled = false
            ready.setMaxZoomPreference(CLOSEST_ZOOM)
            ready.uiSettings.isRotateGesturesEnabled = false
            ready.uiSettings.isTiltGesturesEnabled = false
            map = ready
            onMap(ready)
        }
    }
    var touched by remember { mutableStateOf(false) }
    val line = LocalRouteColor.current
    val casing = LocalRouteCasing.current
    val style = rememberDrivingStyle(map, mapView, styleUrl, { touched }) { addDrawLayers(it, line, casing) }
    StartView(map, style != null, drawing, startArea)
    DrawnOn(style, drawing)
    DrawTouches(mapView, map, style, drawing, gestures, byHand)
    Box(modifier.onTouched { touched = it }) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (style?.sources?.isNotEmpty() == true) MapCredit(map, Modifier.align(Alignment.BottomEnd))
    }
}

/** Tells whether a finger is down, and leaves the touch to what is under it. */
private fun Modifier.onTouched(tell: (Boolean) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) tell(awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed })
        }
    }

/** Once: the line drawn so far, else what the map showed before, else where the driver is. */
@Composable
private fun StartView(
    map: MapLibreMap?,
    styled: Boolean,
    drawing: Drawing,
    startArea: () -> MapArea?,
) {
    val context = LocalContext.current
    // The style is loaded again at dusk and dawn, which must not take the driver elsewhere.
    var placed by remember(map) { mutableStateOf(false) }
    val points by rememberUpdatedState(drawing.trace.points)
    LaunchedEffect(map, styled) {
        val ready = map?.takeIf { styled && !placed } ?: return@LaunchedEffect
        placed = true
        val last = points.lastOrNull()
        val near = startArea()?.takeIf { it.east > it.west && it.east - it.west < NEAR_DEG }
        val view: CameraUpdate? =
            when {
                last != null -> CameraUpdateFactory.newLatLngZoom(LatLng(last.lat, last.lng), START_ZOOM)
                near != null -> CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(near.north, near.east, near.south, near.west), 0)
                else -> herePoint(context)?.let { CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lng), START_ZOOM) }
            }
        view?.let(ready::moveCamera)
    }
}

@Composable
private fun DrawnOn(
    style: Style?,
    drawing: Drawing,
) {
    LaunchedEffect(style, drawing.trace, drawing.selected) {
        val loaded = style ?: return@LaunchedEffect
        showLine(loaded, drawing.trace.line())
        showLocked(loaded, drawing.trace)
        showPoints(loaded, POINTS_SOURCE, drawing.trace.points)
        showPoints(
            loaded,
            STOPS_SOURCE,
            drawing.trace.spots
                .filter { it.stop }
                .map { it.at },
        )
        showPoints(loaded, PICKED_SOURCE, listOfNotNull(drawing.selected?.let(drawing.trace.points::getOrNull)))
    }
}

private fun addDrawLayers(
    style: Style,
    line: Color,
    casing: Color,
) {
    listOf(LINE_SOURCE, LOCKED_SOURCE, POINTS_SOURCE, STOPS_SOURCE, PICKED_SOURCE).forEach { style.addSource(GeoJsonSource(it)) }
    listOf("dw-draw-casing" to (casing to routeCasingWidth()), "dw-draw-route" to (line to routeWidth())).forEach { (id, look) ->
        style.addUnderNames(
            LineLayer(id, LINE_SOURCE).withProperties(
                PropertyFactory.lineColor(look.first.toArgb()),
                PropertyFactory.lineWidth(look.second),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    style.addUnderNames(
        LineLayer(LOCKED_SOURCE, LOCKED_SOURCE).withProperties(
            PropertyFactory.lineColor(casing.toArgb()),
            PropertyFactory.lineWidth(LOCKED_WIDTH),
        ),
    )
    style.addLayer(dots(POINTS_SOURCE, POINT_RADIUS, Color.White, Navy))
    style.addLayer(dots(STOPS_SOURCE, STOP_RADIUS, Navy, Color.White))
    style.addLayer(dots(PICKED_SOURCE, PICKED_RADIUS, line, casing))
}

private fun dots(
    source: String,
    radius: Float,
    fill: Color,
    edge: Color,
): CircleLayer =
    CircleLayer(source, source).withProperties(
        PropertyFactory.circleRadius(radius),
        PropertyFactory.circleColor(fill.toArgb()),
        PropertyFactory.circleStrokeColor(edge.toArgb()),
        PropertyFactory.circleStrokeWidth(POINT_STROKE),
    )

/** A second line inside the route marks what no change may touch. */
private fun showLocked(
    style: Style,
    trace: Trace,
) {
    val locked =
        trace.legs.indices.filter { trace.legs[it].locked }.map { index ->
            Feature.fromGeometry(LineString.fromLngLats(trace.legLine(index).map { GeoPoint.fromLngLat(it.lng, it.lat) }))
        }
    style.getSourceAs<GeoJsonSource>(LOCKED_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(locked))
}

internal fun showLine(
    style: Style,
    line: List<Point>,
) {
    val source = style.getSourceAs<GeoJsonSource>(LINE_SOURCE) ?: return
    if (line.size < 2) {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    } else {
        source.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(line.map { GeoPoint.fromLngLat(it.lng, it.lat) })))
    }
}

internal fun showPoints(
    style: Style,
    id: String,
    points: List<Point>,
) {
    val features = points.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
    style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(features))
}

/** Moves back until all of [line] is seen. */
internal fun MapLibreMap.showWhole(line: List<Point>) {
    if (line.distinct().size < 2) return
    val bounds = LatLngBounds.Builder().includes(line.map { LatLng(it.lat, it.lng) }).build()
    animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, (minOf(width, height) * EDGE).toInt()))
}
