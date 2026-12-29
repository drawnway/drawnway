package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.DriveState

/** The speed, when the trip ends and the buttons of one tap: in one row where it fits, else one under another. */
@Composable
internal fun DriveHeader(
    current: DriveState?,
    preferences: Preferences,
    trip: TripView,
    onMute: () -> Unit,
    onClosed: () -> Unit,
) {
    val gauges = @Composable { SpeedGauges(current, preferences.speedometer, trip, preferences.limitOnlyAbove) }
    val menu = menuInTripPanel()
    val openMenu = LocalOpenMenu.current
    // A question about a trip that paused meanwhile does not come back with it.
    val askingClosed = rememberSaveable(trip.paused, trip.ownRoute) { mutableStateOf(false) }
    val buttons = @Composable {
        if (menu) {
            FilledTonalIconButton(onClick = openMenu, modifier = Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_menu), stringResource(R.string.menu))
            }
        }
        if (trip.ownRoute != null && !trip.paused) RoadClosedButton(trip.ownRoute, trip.closing, onClosed, askingClosed)
        MuteButton(preferences.muted, onMute)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val head = tripHead(maxWidth.value, LocalDensity.current.fontScale, menu)
        if (head == TripHead.OneRow) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                gauges()
                Column(Modifier.weight(1f)) { DriveStatus(current, trip) }
                buttons()
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val round = @Composable { modifier: Modifier ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), modifier = modifier) { buttons() }
                }
                if (head == TripHead.AllBelow) {
                    gauges()
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        gauges()
                        if (head == TripHead.StatusBelow) {
                            round(Modifier.weight(1f))
                        } else {
                            Column(Modifier.weight(1f)) { DriveStatus(current, trip) }
                        }
                    }
                }
                if (head != TripHead.ButtonsBelow) Column { DriveStatus(current, trip) }
                if (head != TripHead.StatusBelow) round(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun DriveStatus(
    current: DriveState?,
    trip: TripView,
) {
    when {
        trip.paused -> {
            Text(stringResource(R.string.paused), fontSize = 22.sp, style = MaterialTheme.typography.titleLarge)
        }

        current == null -> {
            Text(stringResource(R.string.waiting_for_gps), fontSize = 22.sp, style = MaterialTheme.typography.titleLarge)
            trip.lengthM?.let {
                Text(
                    rememberDistanceText(it),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // With no route there is no arrival to tell, nor a distance left.
        !trip.freeDrive -> {
            TripProgress(current)
        }
    }
}
