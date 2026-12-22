package app.drawnway.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.DriveState
import app.drawnway.core.TripTotals
import kotlinx.coroutines.flow.StateFlow
import java.time.ZoneId

private val SPEED_SIZE = 64.dp
private val SPEED_DIGITS = 24.dp
private val SPEED_UNIT = 11.dp

/** "25 min" or "1 h 05 min" for [seconds], written again only when the minute changes. */
@Composable
internal fun rememberDurationText(seconds: Double): String {
    val shown = shownDuration(seconds)
    val resources = LocalResources.current
    return remember(shown, resources) {
        if (shown.hours == 0) {
            resources.getString(R.string.duration_minutes, shown.minutes)
        } else {
            resources.getString(R.string.duration_hours, shown.hours, shown.minutes)
        }
    }
}

/** The time of day the trip ends, written again only when its minute changes. */
@Composable
private fun rememberArrivalText(timeLeftSeconds: Double): String {
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    val twentyFourHours = DateFormat.is24HourFormat(context)
    val minute = arrivalMinute(System.currentTimeMillis(), timeLeftSeconds)
    val pattern = remember(locale, twentyFourHours) { DateFormat.getBestDateTimePattern(locale, if (twentyFourHours) "Hm" else "hm") }
    return remember(minute, locale, pattern) { formatClock(minute, ZoneId.systemDefault(), locale, pattern) }
}

/**
 * What the panel shows during a trip: the speed, when the trip ends, how long and how far
 * that is, and the two controls a driver needs. This is where the panel meets every fix.
 */
@Composable
internal fun DrivingPanel(
    drive: StateFlow<DriveState?>,
    preferences: Preferences,
    trip: TripView,
    onMute: () -> Unit,
    actions: TripActions,
) {
    val current = drive.collectAsStateWithLifecycle().value
    if (trip.demo) {
        Text(stringResource(R.string.demo_drive), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (current != null && preferences.speedometer) SpeedReadout(speedKnown(current, trip.signalLost), current.speeding)
        Column(Modifier.weight(1f)) {
            when {
                trip.paused -> {
                    Text(stringResource(R.string.paused), fontSize = 22.sp, style = MaterialTheme.typography.titleLarge)
                }

                current == null -> {
                    Text(
                        stringResource(R.string.waiting_for_gps),
                        fontSize = 22.sp,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }

                else -> {
                    TripProgress(current)
                }
            }
        }
        // One tap silences the voice and one brings it back, with no menu to open while moving.
        FilledTonalIconButton(onClick = onMute, modifier = Modifier.size(56.dp)) {
            Icon(
                painterResource(if (preferences.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on),
                contentDescription = stringResource(if (preferences.muted) R.string.unmute else R.string.mute),
            )
        }
    }
    if (current != null && trip.lengthM != null) {
        LinearProgressIndicator(
            progress = { tripShare(trip.lengthM, current.remainingM) },
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Paused, the first button is the way back, so it is the filled one.
        if (trip.paused) {
            Button(onClick = actions.resume, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.resume_continue), fontSize = 18.sp, maxLines = 1)
            }
        } else {
            OutlinedButton(onClick = actions.pause, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.pause), fontSize = 18.sp, maxLines = 1)
            }
        }
        // Ending a trip takes a second tap: the button sits where a thumb lands by accident.
        var ending by rememberSaveable { mutableStateOf(false) }
        OutlinedButton(onClick = { ending = true }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.stop), fontSize = 18.sp, maxLines = 1)
        }
        if (ending) EndTripDialog(onEnd = actions.stop, onDismiss = { ending = false })
        val timeLeft = current?.timeLeftS
        if (timeLeft != null) ShareArrival(timeLeft, actions.share)
    }
}

@Composable
private fun EndTripDialog(
    onEnd: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.end_trip_title)) },
        confirmButton = { TextButton(onClick = onEnd, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.stop)) } },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.keep_driving)) }
        },
    )
}

/** Sends the time the trip should end to whoever is waiting. */
@Composable
private fun ShareArrival(
    timeLeftSeconds: Double,
    share: (String) -> Unit,
) {
    val message = stringResource(R.string.arrival_message, rememberArrivalText(timeLeftSeconds))
    FilledTonalIconButton(onClick = { share(message) }, modifier = Modifier.size(56.dp)) {
        Icon(painterResource(R.drawable.ic_share), contentDescription = stringResource(R.string.share_arrival))
    }
}

/** What the panel needs to know of the trip besides the position. */
@Immutable
internal data class TripView(
    val paused: Boolean,
    /** The length of the route, in meters, for the bar that fills as it is driven. */
    val lengthM: Double?,
    /** No position for a while: the speed held is an old one. */
    val signalLost: Boolean = false,
    /** The route drives itself. Said on the panel, so a demo is never taken for the road. */
    val demo: Boolean = false,
)

/** The arrival time over the time and distance left. Without a time yet, the distance alone. */
@Composable
private fun TripProgress(current: DriveState) {
    val distance = rememberDistanceText(current.remainingM)
    val timeLeft = current.timeLeftS
    if (timeLeft == null) {
        Text(stringResource(R.string.remaining, distance), fontSize = 22.sp, style = MaterialTheme.typography.titleLarge)
        return
    }
    val arrival = rememberArrivalText(timeLeft)
    val spoken = stringResource(R.string.arrival_at, arrival)
    Text(
        text = arrival,
        fontSize = 26.sp,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.headlineSmall,
        maxLines = 1,
        modifier = Modifier.semantics { contentDescription = spoken },
    )
    Text(
        text = "${rememberDurationText(timeLeft)} · $distance",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The speed, in a disc that turns red over the limit. Its text does not grow with the font
 * setting: it is a gauge with a fixed size, already larger than body text at its largest.
 */
@Composable
private fun SpeedReadout(
    speedKph: Double?,
    speeding: Boolean,
) {
    val units = LocalUnits.current
    // A dash for a speed nobody knows: the last one read is not the speed now.
    val speed = speedKph?.let { shownSpeed(it, units).toString() } ?: "\u2013"
    val unit = speedUnit(units)
    val spoken = if (speedKph == null) stringResource(R.string.signal_lost_title) else "$speed $unit"
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    Surface(
        shape = CircleShape,
        color = if (speeding) colors.error else colors.surfaceVariant,
        contentColor = if (speeding) colors.onError else colors.onSurfaceVariant,
        modifier = Modifier.size(SPEED_SIZE).clearAndSetSemantics { contentDescription = spoken },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(speed, fontSize = with(density) { SPEED_DIGITS.toSp() }, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(unit, fontSize = with(density) { SPEED_UNIT.toSp() }, maxLines = 1)
        }
    }
}

/** The end of a trip: that the driver arrived, and how far and how long the drive was. */
@Composable
internal fun ArrivedSummary(
    totals: TripTotals?,
    share: (String) -> Unit,
) {
    Text(stringResource(R.string.arrived), style = MaterialTheme.typography.headlineSmall)
    if (totals != null) {
        Text(
            text = "${rememberDistanceText(totals.distanceM)} · ${rememberDurationText(totals.durationS)}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val units = LocalUnits.current
        val unit = speedUnit(units)
        val average = "${shownSpeed(totals.averageKph, units)} $unit"
        val top = "${shownSpeed(totals.topKph, units)} $unit"
        Text(
            text = stringResource(R.string.trip_speeds, average, top),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val message = stringResource(R.string.trip_message, rememberDistanceText(totals.distanceM), rememberDurationText(totals.durationS))
        OutlinedButton(onClick = { share(message) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(stringResource(R.string.share_trip), fontSize = 18.sp)
        }
    }
}

/** A trip the app was closed under, offered again. */
@Composable
internal fun ResumeOffer(
    routeName: String,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column {
        Text(stringResource(R.string.resume_trip), style = MaterialTheme.typography.titleMedium)
        Text(
            routeName,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.resume_continue)) }
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.permission_not_now))
            }
        }
    }
}

/**
 * The speed to show, or null when it is not known now: with no signal, and while positions are
 * refused or not believed yet, the last speed read is an old one.
 */
internal fun speedKnown(
    drive: DriveState,
    signalLost: Boolean,
): Double? = drive.speedKph.takeUnless { signalLost || !drive.confident }
