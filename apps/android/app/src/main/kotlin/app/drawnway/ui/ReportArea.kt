package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import app.drawnway.core.MapArea
import org.maplibre.android.maps.MapLibreMap

/** Tells [onArea] the part of the map on screen each time the map comes to rest. */
@Composable
internal fun ReportArea(
    map: MapLibreMap?,
    onArea: (MapArea) -> Unit,
) {
    DisposableEffect(map, onArea) {
        val listener =
            MapLibreMap.OnCameraIdleListener {
                val shown =
                    map
                        ?.projection
                        ?.visibleRegion
                        ?.latLngBounds
                if (shown != null) onArea(MapArea(shown.latitudeSouth, shown.longitudeWest, shown.latitudeNorth, shown.longitudeEast))
            }
        map?.addOnCameraIdleListener(listener)
        onDispose { map?.removeOnCameraIdleListener(listener) }
    }
}
