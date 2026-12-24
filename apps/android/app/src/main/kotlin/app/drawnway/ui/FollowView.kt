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
import app.drawnway.core.DriveState
import kotlin.math.log2

private const val SLOW_KPH = 30.0
private const val FAST_KPH = 100.0
private const val SLOW_ZOOM = 17.5
private const val FAST_ZOOM = 15.5
private const val SLOW_TILT = 50.0
private const val FAST_TILT = 60.0

/** At this distance from a hard junction the usual view in town still shows it, under the banner. */
private const val SEEN_FROM_M = 90.0

/** The closest look at a hard junction, and how much flatter it is than the view of the road. */
private const val CLOSE_UP_ZOOM = 18.8
private const val CLOSE_UP_TILT = 25.0

/** The most the zoom changes from one position to the next, so that the map never lurches. */
private const val ZOOM_STEP = 0.45
private const val MIN_GLIDE_MS = 300L
private const val MAX_GLIDE_MS = 2_000L
private const val FULL_FRAMES = 60

/** The cap while the map follows the vehicle. A glide looks the same at half the frames, for much less battery. */
private const val FOLLOWING_FRAMES = 30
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
 * The view when a hard junction is [distanceM] ahead: closer and flatter the nearer it is, so
 * that it fills the map and stays between the vehicle and the banner. [usual] when it is far.
 */
internal fun closeUp(
    usual: FollowView,
    distanceM: Double?,
): FollowView {
    if (distanceM == null || !distanceM.isFinite()) return usual
    val wanted = SLOW_ZOOM + log2(SEEN_FROM_M / distanceM.coerceAtLeast(1.0))
    val zoom = wanted.coerceAtMost(CLOSE_UP_ZOOM)
    if (zoom <= usual.zoom) return usual
    val share = ((zoom - usual.zoom) / (CLOSE_UP_ZOOM - usual.zoom)).coerceIn(0.0, 1.0)
    return FollowView(zoom, tilt = usual.tilt + share * (minOf(usual.tilt, CLOSE_UP_TILT) - usual.tilt))
}

/** The zoom to go to next on the way from [from] to [to]. */
internal fun zoomStep(
    from: Double?,
    to: Double,
): Double = if (from == null) to else to.coerceIn(from - ZOOM_STEP, from + ZOOM_STEP)

/** Where the camera and the vehicle picture go for a position, and which way they face. */
internal data class CameraAim(
    val lat: Double,
    val lng: Double,
    val bearingDeg: Double,
)

/**
 * A moment ahead of the position when the core says where that is: the camera glides there, so
 * it arrives when the vehicle does and not a position later.
 */
internal fun cameraAim(state: DriveState): CameraAim {
    val ahead = state.ahead ?: return CameraAim(state.position.lat, state.position.lng, state.bearingDeg)
    return CameraAim(ahead.position.lat, ahead.position.lng, ahead.bearingDeg)
}

/** The way the vehicle picture faces, with north at the top. North until there is a position. */
internal fun headingOf(state: DriveState?): Float = state?.let { cameraAim(it).bearingDeg.toFloat() } ?: 0f

/**
 * How long the camera takes to reach a new position: the time since the one before, so the
 * map moves at one steady speed whatever the rate of the GPS. A gap is not glided across.
 */
internal fun glideMillis(sinceLastFixMs: Long): Int = sinceLastFixMs.coerceIn(MIN_GLIDE_MS, MAX_GLIDE_MS).toInt()

/** The most frames the map draws in a second. */
internal fun frameCap(
    saving: Boolean,
    following: Boolean = false,
): Int =
    when {
        saving -> SAVING_FRAMES
        following -> FOLLOWING_FRAMES
        else -> FULL_FRAMES
    }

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
