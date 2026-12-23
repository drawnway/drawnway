package app.drawnway.ui

import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.drawnway.Drawing
import app.drawnway.core.MapArea
import app.drawnway.core.Point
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
import kotlin.math.hypot
import org.maplibre.geojson.Point as GeoPoint

private const val LINE_SOURCE = "dw-draw-line"
private const val POINTS_SOURCE = "dw-draw-points"
private const val PICKED_SOURCE = "dw-draw-picked"
private const val POINT_RADIUS = 8f
private const val PICKED_RADIUS = 12f
private const val POINT_STROKE = 3f
private const val START_ZOOM = 15.0

/** A view wider than this, in degrees, says nothing of where the driver means to draw. */
private const val NEAR_DEG = 2.0

/** Half of the smallest target a finger can be asked to hit. */
private val REACH = 24.dp

/** What a finger does on the map of a drawing. */
internal class DrawGestures(
    val add: (Point) -> Unit,
    val select: (Int) -> Unit,
    val move: (Int, Point) -> Unit,
)

/** The map under a drawing: a tap adds a point, and a point held is dragged. */
@Composable
internal fun DrawMap(
    styleUrl: String,
    drawing: Drawing,
    startArea: () -> MapArea?,
    gestures: DrawGestures,
    onMap: (MapLibreMap) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val mapView = rememberMapView(context)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styled by remember { mutableStateOf<Pair<String, Style>?>(null) }
    // The style of the address asked for now: the one before must not be touched any more.
    val style = styled?.takeIf { it.first == styleUrl }?.second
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
    val line = LocalRouteColor.current
    val casing = LocalRouteCasing.current
    LaunchedEffect(map, styleUrl) {
        val ready = map ?: return@LaunchedEffect
        styled = null
        val loaded = loadDrivingStyle(styleUrl) { uri -> ready.awaitStyle(mapView, uri) } ?: return@LaunchedEffect
        addDrawLayers(loaded, line, casing)
        styled = styleUrl to loaded
    }
    StartView(map, style != null, drawing, startArea)
    DrawnOn(style, drawing)
    DrawTouches(mapView, map, style, drawing, gestures)
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (style?.sources?.isNotEmpty() == true) MapCredit(map, Modifier.align(Alignment.BottomEnd))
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
        showPoints(loaded, POINTS_SOURCE, drawing.trace.points)
        showPoints(loaded, PICKED_SOURCE, listOfNotNull(drawing.selected?.let(drawing.trace.points::getOrNull)))
    }
}

@Composable
private fun DrawTouches(
    mapView: MapView,
    map: MapLibreMap?,
    style: Style?,
    drawing: Drawing,
    gestures: DrawGestures,
) {
    val points by rememberUpdatedState(drawing.trace.points)
    val now by rememberUpdatedState(gestures)
    val reachPx = with(LocalDensity.current) { REACH.toPx() }
    DisposableEffect(mapView, map, style) {
        if (map == null || style == null) return@DisposableEffect onDispose {}
        val tap =
            MapLibreMap.OnMapClickListener { at ->
                now.add(Point(at.latitude, at.longitude))
                true
            }
        val drag =
            PointDrag(
                map = map,
                reachPx = reachPx,
                slopPx = ViewConfiguration.get(mapView.context).scaledTouchSlop.toFloat(),
                points = { points },
                preview = { showPoints(style, POINTS_SOURCE, it) },
                gestures = { now },
            )
        map.addOnMapClickListener(tap)
        mapView.setOnTouchListener(drag)
        onDispose {
            map.removeOnMapClickListener(tap)
            mapView.setOnTouchListener(null)
        }
    }
}

/**
 * Takes a touch that starts on a point, so the map stays still under it: let go where it was,
 * it picks the point, and let go elsewhere, it moves it. Every other touch is the map's.
 */
private class PointDrag(
    private val map: MapLibreMap,
    private val reachPx: Float,
    private val slopPx: Float,
    private val points: () -> List<Point>,
    private val preview: (List<Point>) -> Unit,
    private val gestures: () -> DrawGestures,
) : View.OnTouchListener {
    private var held: Int? = null
    private var down = PointF()
    private var dragged = false

    /** A second finger came down: the rest of this touch does nothing. */
    private var given = false

    override fun onTouch(
        view: View,
        event: MotionEvent,
    ): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) start(event)
        val index = held ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag(index, event)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> giveUp()
            MotionEvent.ACTION_UP -> finish(view, index, event)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) held = null
        return true
    }

    private fun start(event: MotionEvent) {
        down = PointF(event.x, event.y)
        dragged = false
        given = false
        held =
            points()
                .map { map.projection.toScreenLocation(LatLng(it.lat, it.lng)) }
                .withIndex()
                .map { (index, at) -> index to hypot(at.x - event.x, at.y - event.y) }
                .filter { it.second <= reachPx }
                .minByOrNull { it.second }
                ?.first
    }

    private fun drag(
        index: Int,
        event: MotionEvent,
    ) {
        dragged = dragged || hypot(event.x - down.x, event.y - down.y) > slopPx
        if (given || !dragged) return
        val to = under(event)
        preview(points().mapIndexed { at, point -> if (at == index) to else point })
    }

    private fun finish(
        view: View,
        index: Int,
        event: MotionEvent,
    ) {
        if (given) return
        view.performClick()
        if (dragged) gestures().move(index, under(event)) else gestures().select(index)
    }

    private fun giveUp() {
        given = true
        preview(points())
    }

    private fun under(event: MotionEvent): Point {
        val at = map.projection.fromScreenLocation(PointF(event.x, event.y))
        return Point(at.latitude, at.longitude)
    }
}

private fun addDrawLayers(
    style: Style,
    line: Color,
    casing: Color,
) {
    listOf(LINE_SOURCE, POINTS_SOURCE, PICKED_SOURCE).forEach { style.addSource(GeoJsonSource(it)) }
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
    style.addLayer(dots(POINTS_SOURCE, POINT_RADIUS, Color.White, Navy))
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

private fun showLine(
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

private fun showPoints(
    style: Style,
    id: String,
    points: List<Point>,
) {
    val features = points.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
    style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(features))
}
