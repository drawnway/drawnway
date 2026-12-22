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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.ACTION_PAUSE
import app.drawnway.ACTION_RESUME
import app.drawnway.ACTION_STOP
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.DriveState
import app.drawnway.deviceCountry
import app.drawnway.tripCommand
import kotlinx.coroutines.flow.StateFlow

/** The shape of the small window: wide and low, as the banner it shows. */
private val WINDOW_SHAPE = Rational(2, 1)
private val WINDOW_SIGN = 44.dp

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
    val inWindow =
        floating &&
            try {
                enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(WINDOW_SHAPE).build())
            } catch (_: IllegalStateException) {
                // The device has no such window, or the app is not on screen to be moved into one.
                false
            }
    if (!inWindow) moveTaskToBack(true)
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
    DisposableEffect(activity, wanted, showing) {
        val params = PictureInPictureParams.Builder().setAspectRatio(WINDOW_SHAPE).setActions(activity.windowActions(showing))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The system moves the app into the window by itself, on the gesture that leaves it,
            // and shrinks the whole screen into it.
            val screen = Rect().also(activity.window.decorView::getGlobalVisibleRect)
            activity.setPictureInPictureParams(params.setSourceRectHint(screen).setAutoEnterEnabled(wanted).build())
            onDispose { activity.setPictureInPictureParams(params.setAutoEnterEnabled(false).build()) }
        } else {
            // Older versions are asked each time the driver leaves.
            activity.setPictureInPictureParams(params.build())
            val leaving = Runnable { if (wanted) activity.enterPictureInPictureMode(params.build()) }
            activity.addOnUserLeaveHintListener(leaving)
            onDispose { activity.removeOnUserLeaveHintListener(leaving) }
        }
    }
    return floating
}

/**
 * Draws the trip in the small window while the app is in it, and says whether it did. There
 * is room for the next turn and nothing else: the map is not drawn there, which also spares
 * the battery. A trip stopped from the window leaves nothing to show, so the window closes.
 */
@Composable
internal fun floatingTrip(
    activity: ComponentActivity,
    state: UiState,
    drive: StateFlow<DriveState?>,
): Boolean {
    val showing = floatingOf(state.phase, state.paused)
    val floating = rememberFloating(activity, showing == Floating.Trip && state.preferences.floatingWindow, showing)
    if (!floating) return false
    LaunchedEffect(showing) { if (showing == Floating.Nothing) activity.moveTaskToBack(true) }
    val units = state.preferences.unitsIn(deviceCountry())
    CompositionLocalProvider(LocalUnits provides units) {
        when (showing) {
            Floating.Trip -> FloatingSign(drive, toPlace = state.route?.toPlace != null)
            Floating.Paused -> FloatingText(stringResource(R.string.paused))
            Floating.Arrived -> FloatingText(stringResource(R.string.arrived))
            Floating.Nothing -> FloatingText("")
        }
    }
    return true
}

/**
 * The trip as it fits in the small window: the sign of what comes next and how far it is.
 * Off the route it is the way back, and on a trip straight to a place the way to it.
 */
@Composable
private fun FloatingSign(
    drive: StateFlow<DriveState?>,
    toPlace: Boolean,
) {
    val hud = LocalHudColors.current
    val current = drive.collectAsStateWithLifecycle().value
    val toward = current?.turnTowardDeg?.toFloat()?.let(::toward)
    val away = current?.offRouteByM?.takeIf { current.offRoute }
    val next = current?.next
    val meters = if (toPlace) current?.remainingM else away ?: next?.distanceM
    val warn = away != null && !toPlace
    val color = if (warn) hud.onWarning else hud.onSurface
    val distance = meters?.let { rememberDistanceText(it) }.orEmpty()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        modifier =
            Modifier
                .fillMaxSize()
                .background(if (warn) hud.warning else hud.surface)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = distance },
    ) {
        val icon = Modifier.size(WINDOW_SIGN)
        when {
            toward != null && (toPlace || warn) -> TowardArrow(toward.arrowDeg, color, icon)
            next != null && !toPlace && !warn -> SignIcon(next.sign, color, icon)
        }
        Text(distance, color = color, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A few words in the small window, when there is no turn to show. */
@Composable
private fun FloatingText(text: String) {
    val hud = LocalHudColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().background(hud.surface).padding(horizontal = 12.dp),
    ) {
        Text(
            text,
            color = hud.onSurface,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
