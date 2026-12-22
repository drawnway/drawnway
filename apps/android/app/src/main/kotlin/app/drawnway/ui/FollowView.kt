package app.drawnway.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private const val SLOW_KPH = 30.0
private const val FAST_KPH = 100.0
private const val SLOW_ZOOM = 17.0
private const val FAST_ZOOM = 15.0
private const val SLOW_TILT = 45.0
private const val FAST_TILT = 60.0
private const val MIN_GLIDE_MS = 300L
private const val MAX_GLIDE_MS = 2_000L
private const val FULL_FRAMES = 60
private const val SAVING_FRAMES = 20

/** How the camera looks at the road while it follows the vehicle. */
internal data class FollowView(
    val zoom: Double,
    val tilt: Double,
)

/**
 * Close and flatter in town, where the next corner matters, and higher with more road ahead
 * on a fast road. With [flat] the map is not tilted, which draws fewer tiles.
 */
internal fun followView(
    speedKph: Double,
    flat: Boolean,
    /** Zoom levels the driver adds: closer or farther than the speed asks for. */
    closer: Double = 0.0,
): FollowView {
    val pace = if (speedKph.isFinite()) ((speedKph - SLOW_KPH) / (FAST_KPH - SLOW_KPH)).coerceIn(0.0, 1.0) else 0.0
    val tilt = if (flat) 0.0 else SLOW_TILT + pace * (FAST_TILT - SLOW_TILT)
    return FollowView(zoom = SLOW_ZOOM + pace * (FAST_ZOOM - SLOW_ZOOM) + closer, tilt = tilt)
}

/**
 * How long the camera takes to reach a new position: the time since the one before, so the
 * map moves at one steady speed whatever the rate of the GPS. A gap is not glided across.
 */
internal fun glideMillis(sinceLastFixMs: Long): Int = sinceLastFixMs.coerceIn(MIN_GLIDE_MS, MAX_GLIDE_MS).toInt()

/** The most frames the map draws in a second. */
internal fun frameCap(saving: Boolean): Int = if (saving) SAVING_FRAMES else FULL_FRAMES

/** Whether the device's battery saver is on, kept current while the screen shows. */
@Composable
internal fun rememberPowerSaving(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var saving by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context, power) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    saving = power?.isPowerSaveMode == true
                }
            }
        // A broadcast only the system sends.
        context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        onDispose { context.unregisterReceiver(receiver) }
    }
    return saving
}
