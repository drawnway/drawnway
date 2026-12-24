package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.maplibre.android.maps.MapLibreMap

/** Whether the driver moved the map since the vehicle was last seen. Seen again, the map follows it as before. */
@Composable
internal fun movedByHand(
    map: MapLibreMap?,
    blind: Boolean,
): Boolean {
    var moved by remember(blind) { mutableStateOf(false) }
    DisposableEffect(map, blind) {
        val byHand =
            MapLibreMap.OnCameraMoveStartedListener { why ->
                if (blind && why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) moved = true
            }
        map?.addOnCameraMoveStartedListener(byHand)
        onDispose { map?.removeOnCameraMoveStartedListener(byHand) }
    }
    return moved
}
