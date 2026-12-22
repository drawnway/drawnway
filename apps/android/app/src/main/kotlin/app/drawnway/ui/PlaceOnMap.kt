package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import app.drawnway.core.Point
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/** Close enough to see the streets around a place. A closer view is left as it is. */
private const val PLACE_ZOOM = 15.0
private const val MOVE_MS = 600

/** A place the map goes to, and what a long press on the map does. */
data class PlaceTarget(
    val focus: Point? = null,
    /** Null while a long press should do nothing, as during a trip. */
    val onLongPress: ((Point) -> Unit)? = null,
)

/** Brings the place into view, and reports a long press as the point under the finger. */
@Composable
internal fun PlaceOnMap(
    map: MapLibreMap?,
    style: Style?,
    target: PlaceTarget,
) {
    val focus = target.focus
    LaunchedEffect(map, style, focus) {
        if (map == null || style == null || focus == null) return@LaunchedEffect
        val zoom = maxOf(map.cameraPosition.zoom, PLACE_ZOOM)
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(focus.lat, focus.lng), zoom), MOVE_MS)
    }
    val onLongPress = target.onLongPress
    DisposableEffect(map, onLongPress) {
        val listener =
            MapLibreMap.OnMapLongClickListener { at ->
                onLongPress?.invoke(Point(at.latitude, at.longitude))
                onLongPress != null
            }
        map?.addOnMapLongClickListener(listener)
        onDispose { map?.removeOnMapLongClickListener(listener) }
    }
}
