package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Preferences
import app.drawnway.ThemeChoice
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import app.drawnway.core.isNight
import app.drawnway.nav.lastKnownPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The sun moves a quarter of a degree a minute: asking more often changes nothing on screen. */
private const val SUN_CHECK_MS = 60_000L

/**
 * Whether it is night where the driver is: at the vehicle on a trip, else at the [start] of the
 * route that is open, else at the last place the device knew. Null when [wanted] is off or no place is known, and the device decides.
 * The core works it out from the place and the time. The position never leaves the device.
 */
@Composable
internal fun rememberNight(
    drive: StateFlow<DriveState?>,
    start: Point?,
    wanted: Boolean,
): Boolean? {
    val context = LocalContext.current
    return produceState<Boolean?>(null, drive, start, wanted) {
        value = null
        while (wanted) {
            val place = drive.value?.position ?: start ?: context.lastKnownPoint()
            value = place?.let { isNight(it.lat, it.lng, System.currentTimeMillis()) }
            delay(SUN_CHECK_MS)
        }
    }.value
}

/** Whether the trip is in a long tunnel now, where a light screen dazzles eyes used to the dark. */
@Composable
internal fun rememberTunnel(drive: StateFlow<DriveState?>): Boolean {
    val inside = remember(drive) { drive.map { it?.inTunnel == true }.distinctUntilChanged() }
    return inside.collectAsStateWithLifecycle(initialValue = false).value
}

/**
 * Whether the app is drawn dark. A dark screen takes less from the battery on many phones, so a trip that saves
 * it is dark, except for the driver who asked for light: they may need it to read the map in the sun.
 */
internal fun Preferences.isDark(
    deviceDark: Boolean,
    night: Boolean?,
    driving: Boolean,
    tunnel: Boolean = false,
    /** The device saves its battery, whatever the switch of the app says. */
    deviceSaving: Boolean = false,
): Boolean {
    val saves = driving && (saveBattery || deviceSaving)
    return when (theme) {
        // Until a place is known, the device decides.
        ThemeChoice.Daylight -> tunnel || saves || night ?: deviceDark

        ThemeChoice.System -> saves || deviceDark

        ThemeChoice.Light -> false

        ThemeChoice.Dark -> true
    }
}
