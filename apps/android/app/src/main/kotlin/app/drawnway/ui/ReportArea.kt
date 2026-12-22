package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.IntSize
import app.drawnway.core.MapArea
import org.maplibre.android.maps.MapLibreMap

/**
 * Tells [onArea] the part of the map on screen: at once, each time the map comes to rest, and
 * when the map changes [size] in width or in height, which shows more or less of it with no move
 * of the camera.
 */
@Composable
internal fun ReportArea(
    map: MapLibreMap?,
    size: IntSize,
    onArea: (MapArea) -> Unit,
) {
    DisposableEffect(map, size, onArea) {
        val report = {
            val shown =
                map
                    ?.projection
                    ?.visibleRegion
                    ?.latLngBounds
            if (shown != null) onArea(MapArea(shown.latitudeSouth, shown.longitudeWest, shown.latitudeNorth, shown.longitudeEast))
        }
        val listener = MapLibreMap.OnCameraIdleListener { report() }
        map?.addOnCameraIdleListener(listener)
        // A map already at rest moves no more, and its area is wanted all the same.
        report()
        onDispose { map?.removeOnCameraIdleListener(listener) }
    }
}
