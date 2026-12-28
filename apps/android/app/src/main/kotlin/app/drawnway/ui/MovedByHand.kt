package app.drawnway.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.R
import app.drawnway.VehicleLook
import app.drawnway.core.DriveState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point as GeoPoint

/** Left alone for this long, the map goes back to the vehicle by itself: a driver must not have to ask for it. */
private const val LOOK_MS = 15_000L
private const val VEHICLE = "vehicle-left"

/** Whether the driver took the map from the vehicle, to see what is ahead. */
@Stable
internal class HandHeld {
    var moved by mutableStateOf(false)
        private set

    /** Whether it is being moved right now. */
    var moving by mutableStateOf(false)
        private set

    fun takes() {
        moved = true
        moving = true
    }

    fun rests() {
        moving = false
    }

    fun letGo() {
        moved = false
        moving = false
    }
}

/**
 * Follows what the hand does to the map of a trip. While [blind] nobody knows where the vehicle
 * is, so the map stays where it was put.
 */
@Composable
internal fun rememberHandHeld(
    map: MapLibreMap?,
    underway: Boolean,
    blind: Boolean,
): HandHeld {
    val hand = remember(underway) { HandHeld() }
    DisposableEffect(map, hand) {
        val byHand =
            MapLibreMap.OnCameraMoveStartedListener { why ->
                if (underway && why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) hand.takes()
            }
        val rested = MapLibreMap.OnCameraIdleListener { hand.rests() }
        map?.addOnCameraMoveStartedListener(byHand)
        map?.addOnCameraIdleListener(rested)
        onDispose {
            map?.removeOnCameraMoveStartedListener(byHand)
            map?.removeOnCameraIdleListener(rested)
        }
    }
    // The wait is counted from the end of a move, and starts again with the next.
    LaunchedEffect(hand, hand.moved, hand.moving, blind) {
        if (blind || !hand.moved || hand.moving) return@LaunchedEffect
        delay(LOOK_MS)
        hand.letGo()
    }
    return hand
}

/** Goes back to the vehicle at once. */
@Composable
internal fun FollowAgain(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val insets = WindowInsets.safeDrawing.only(lowInsets(LocalPanelBeside.current))
    // The button to mark an alert has the corner.
    val corner = if (LocalOwnAlerts.current.marks) MARK_ALERT_ROOM else 0.dp
    ElevatedButton(
        onClick = onClick,
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        modifier =
            modifier
                .windowInsetsPadding(insets)
                .padding(end = 12.dp, bottom = 12.dp + MAP_CREDIT_ROOM + corner)
                .heightIn(min = 56.dp),
    ) {
        Icon(painterResource(R.drawable.ic_navigation), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Text(stringResource(R.string.follow_again), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
    }
}

/** The vehicle as a mark on the map, for while the map is not the one that follows it. */
@Composable
internal fun VehicleOnMap(
    style: Style?,
    drive: StateFlow<DriveState?>,
    look: VehicleLook,
    sizePx: Int,
) {
    val picture = rememberVehicleBitmap(look, sizePx) ?: return
    val screen = LocalLifecycleOwner.current
    DisposableEffect(style, picture) {
        style?.addImage(VEHICLE, picture.asAndroidBitmap())
        style?.addSource(GeoJsonSource(VEHICLE))
        style?.addLayer(
            SymbolLayer(VEHICLE, VEHICLE).withProperties(
                PropertyFactory.iconImage(VEHICLE),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                // Turned with the map but never lying on it: a tilted map would draw the vehicle flattened.
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            ),
        )
        onDispose {
            // A style replaced by another took its layers along, and throws when it is touched.
            if (style?.isFullyLoaded == true) {
                style.removeLayer(VEHICLE)
                style.removeSource(VEHICLE)
                style.removeImage(VEHICLE)
            }
        }
    }
    LaunchedEffect(style, picture, drive, screen) {
        screen.whileShown {
            drive.filterNotNull().collect { state ->
                val at = GeoPoint.fromLngLat(state.position.lng, state.position.lat)
                style?.getSourceAs<GeoJsonSource>(VEHICLE)?.setGeoJson(at)
                style?.getLayer(VEHICLE)?.setProperties(PropertyFactory.iconRotate(headingOf(state)))
            }
        }
    }
}
