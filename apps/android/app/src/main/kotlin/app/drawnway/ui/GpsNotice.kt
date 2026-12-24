package app.drawnway.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.nav.GpsSight
import app.drawnway.nav.gpsSight

private const val TAG = "GpsNotice"

/** What to say over the map of a GPS that does not see the vehicle, or null when all is well. */
@StringRes
internal fun gpsWords(sight: GpsSight): Int? =
    when (sight) {
        GpsSight.Off -> R.string.gps_off
        GpsSight.Silent -> R.string.gps_silent
        GpsSight.Weak -> R.string.gps_weak
        GpsSight.Unknown, GpsSight.Seen -> null
    }

/** What the GPS sees before a trip. During one it is not looked for a second time. */
@Composable
internal fun rememberGpsSight(driving: Boolean): GpsSight {
    if (driving) return GpsSight.Unknown
    val context = LocalContext.current
    val sights = remember(context) { context.gpsSight() }
    return sights.collectAsStateWithLifecycle(GpsSight.Unknown, minActiveState = Lifecycle.State.RESUMED).value
}

/** Says over the map that the GPS is off or silent: before a trip, so that it is known in time, and during one. */
@Composable
internal fun GpsNotice(
    state: UiState,
    sight: GpsSight,
    modifier: Modifier = Modifier,
) {
    if (state.phase == Phase.Driving) {
        // The trip has its own watch over the positions.
        val words = if (state.signalWeak) R.string.gps_weak else R.string.gps_silent
        if (state.signalLost && !state.paused) Notice(words, onClick = null, modifier)
        return
    }
    val context = LocalContext.current
    val words = gpsWords(sight) ?: return
    Notice(words, onClick = { context.openLocationSettings() }.takeIf { sight == GpsSight.Off }, modifier)
}

@Composable
private fun Notice(
    @StringRes words: Int,
    onClick: (() -> Unit)?,
    modifier: Modifier,
) {
    val said = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    val shape = MaterialTheme.shapes.large
    val color = MaterialTheme.colorScheme.errorContainer
    if (onClick == null) {
        Surface(said, shape, color, shadowElevation = 6.dp) { Words(words, trying = true) }
    } else {
        Surface(onClick, said, shape = shape, color = color, shadowElevation = 6.dp) { Words(words, trying = false) }
    }
}

@Composable
private fun Words(
    @StringRes words: Int,
    /** The app goes on looking by itself, and the driver has nothing to do. */
    trying: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (trying) {
            CircularProgressIndicator(
                color = LocalContentColor.current,
                strokeWidth = 3.dp,
                modifier = Modifier.size(22.dp).clearAndSetSemantics { },
            )
        } else {
            Icon(painterResource(R.drawable.ic_warning), contentDescription = null)
        }
        Text(stringResource(words), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 10.dp))
    }
}

private fun Context.openLocationSettings() {
    try {
        startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "The device has no location settings", e)
    }
}
