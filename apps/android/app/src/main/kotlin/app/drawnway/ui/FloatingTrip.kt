package app.drawnway.ui

import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import app.drawnway.ACTION_PAUSE
import app.drawnway.ACTION_RESUME
import app.drawnway.ACTION_STOP
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.DriveState
import app.drawnway.hasSmallWindows
import app.drawnway.signalTitle
import app.drawnway.tripCommand
import kotlinx.coroutines.flow.StateFlow

/** The shape of the small window: wide and low, as the banner it shows. */
private val WINDOW_SHAPE = Rational(2, 1)

/** What the small window shows, by what the trip is doing. */
internal enum class Floating {
    /** A trip under way: the next turn. */
    Trip,

    /** A trip the driver paused: that it is paused, and a way to take it up. */
    Paused,

    /** The trip arrived while the app was in the window. */
    Arrived,

    /** No trip: the window has nothing to show and closes. */
    Nothing,
}

/** What the small window has to show for a screen in this state. */
internal fun floatingOf(
    phase: Phase,
    paused: Boolean,
): Floating =
    when {
        phase == Phase.Driving && paused -> Floating.Paused
        phase == Phase.Driving -> Floating.Trip
        phase == Phase.Arrived -> Floating.Arrived
        else -> Floating.Nothing
    }

/**
 * Leaves the app with the trip still running: into the small window when [floating], and to
 * the back as any other app when not, or when the system refuses the window.
 */
internal fun ComponentActivity.leaveTrip(floating: Boolean) {
    val inWindow = floating && enterWindow(PictureInPictureParams.Builder().setAspectRatio(WINDOW_SHAPE).build())
    if (!inWindow) moveTaskToBack(true)
}

private fun ComponentActivity.enterWindow(params: PictureInPictureParams): Boolean =
    try {
        enterPictureInPictureMode(params)
    } catch (_: IllegalStateException) {
        // The device has no such window, or the app is not on screen to be moved into one.
        false
    }

private fun ComponentActivity.windowAction(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    action: String,
): RemoteAction = RemoteAction(Icon.createWithResource(this, icon), getString(label), getString(label), tripCommand(action))

/** The buttons of the window: what the notification of the trip offers, and nothing else. */
private fun ComponentActivity.windowActions(showing: Floating): List<RemoteAction> =
    when (showing) {
        Floating.Trip -> {
            listOf(
                windowAction(R.drawable.ic_pause, R.string.pause, ACTION_PAUSE),
                windowAction(R.drawable.ic_stop, R.string.stop, ACTION_STOP),
            )
        }

        Floating.Paused -> {
            listOf(
                windowAction(R.drawable.ic_play, R.string.resume_continue, ACTION_RESUME),
                windowAction(R.drawable.ic_stop, R.string.stop, ACTION_STOP),
            )
        }

        Floating.Arrived, Floating.Nothing -> {
            emptyList()
        }
    }

/**
 * Keeps the trip in a small window over other apps when the driver leaves this one, and says
 * whether the app is in that window now. With [wanted] false the app leaves as any other.
 */
@Composable
private fun rememberFloating(
    activity: ComponentActivity,
    wanted: Boolean,
    showing: Floating,
): Boolean {
    var floating by remember { mutableStateOf(activity.isInPictureInPictureMode) }
    DisposableEffect(activity) {
        val changed = Consumer<PictureInPictureModeChangedInfo> { floating = it.isInPictureInPictureMode }
        activity.addOnPictureInPictureModeChangedListener(changed)
        onDispose { activity.removeOnPictureInPictureModeChangedListener(changed) }
    }
    // Asked of a device with no such window, the system throws: nothing is asked of it.
    val able = remember(activity) { activity.hasSmallWindows() }
    DisposableEffect(activity, wanted, showing, able) {
        val params = PictureInPictureParams.Builder().setAspectRatio(WINDOW_SHAPE).setActions(activity.windowActions(showing))
        if (!able) {
            onDispose { }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The system moves the app into the window by itself, on the gesture that leaves it,
            // and shrinks the whole screen into it. What is drawn there is not the screen made
            // small, so it is not stretched from one into the other.
            val screen = Rect().also(activity.window.decorView::getGlobalVisibleRect)
            params.setSourceRectHint(screen).setSeamlessResizeEnabled(false)
            activity.setPictureInPictureParams(params.setAutoEnterEnabled(wanted).build())
            onDispose { activity.setPictureInPictureParams(params.setAutoEnterEnabled(false).build()) }
        } else {
            // Older versions are asked each time the driver leaves.
            activity.setPictureInPictureParams(params.build())
            val leaving = Runnable { if (wanted) activity.enterWindow(params.build()) }
            activity.addOnUserLeaveHintListener(leaving)
            onDispose { activity.removeOnUserLeaveHintListener(leaving) }
        }
    }
    return floating
}

/**
 * Draws the trip in the small window while the app is in it, and [screen] when it is not.
 * There is room for the next turn and nothing else: the map is not drawn there, which also
 * spares the battery. A trip stopped from the window leaves nothing to show, so the window
 * closes. What the screen remembers, as a dialog left open, is kept for when it comes back.
 */
@Composable
internal fun TripWindowOr(
    activity: ComponentActivity,
    state: UiState,
    drive: StateFlow<DriveState?>,
    screen: @Composable () -> Unit,
) {
    val showing = floatingOf(state.phase, state.paused)
    val floating = rememberFloating(activity, showing == Floating.Trip && state.preferences.floatingWindow, showing)
    val kept = rememberSaveableStateHolder()
    if (!floating) {
        kept.SaveableStateProvider(SCREEN_KEY, screen)
        return
    }
    LaunchedEffect(showing) { if (showing == Floating.Nothing) activity.moveTaskToBack(true) }
    val units = state.preferences.unitsInUse
    CompositionLocalProvider(LocalUnits provides units) {
        when (showing) {
            Floating.Trip -> FloatingSign(drive, state.route?.toPlace != null, state.signalTitle(), state.freeDrive, state.toCharger)
            Floating.Paused -> FloatingText(stringResource(R.string.paused))
            Floating.Arrived -> FloatingText(stringResource(R.string.arrived))
            Floating.Nothing -> FloatingText("")
        }
    }
}

private const val SCREEN_KEY = "screen"
