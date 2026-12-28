package app.drawnway.ui

import android.content.res.Resources
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.DrivenWay
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.ArrivalSide
import app.drawnway.core.DriveState
import app.drawnway.core.TripTotals
import kotlinx.coroutines.flow.StateFlow
import java.time.ZoneId

private val SPEED_SIZE = 64.dp
internal val SPEED_RING = 4.dp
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

/** "40 s", "25 min" or "1 h 05 min" for a time that has passed: what was driven, never rounded up. */
@Composable
internal fun rememberElapsedText(seconds: Double): String {
    val shown = shownElapsed(seconds)
    val resources = LocalResources.current
    return remember(shown, resources) {
        when {
            shown.hours > 0 -> resources.getString(R.string.duration_hours, shown.hours, shown.minutes)
            shown.minutes > 0 -> resources.getString(R.string.duration_minutes, shown.minutes)
            else -> resources.getString(R.string.duration_seconds, shown.seconds)
        }
    }
}

/** The time of day a trip with [timeLeftSeconds] to go ends, as the device writes the time. */
internal fun arrivalText(
    resources: Resources,
    twentyFourHours: Boolean,
    timeLeftSeconds: Double,
): String {
    val locale = resources.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (twentyFourHours) "Hm" else "hm")
    return formatClock(arrivalMinute(System.currentTimeMillis(), timeLeftSeconds), ZoneId.systemDefault(), locale, pattern)
}

/** The time of day the trip ends, written again only when its minute changes. */
@Composable
internal fun rememberArrivalText(
    timeLeftSeconds: Double,
    /** Without the half of the day, where there is no room for it. */
    short: Boolean = false,
): String {
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    val twentyFourHours = DateFormat.is24HourFormat(context)
    val minute = arrivalMinute(System.currentTimeMillis(), timeLeftSeconds)
    val pattern =
        remember(locale, twentyFourHours, short) {
            val whole = DateFormat.getBestDateTimePattern(locale, if (twentyFourHours) "Hm" else "hm")
            if (short) whole.withoutDayHalf() else whole
        }
    // Over a zone border the minute of the arrival stays, and the clock it is read on does not.
    val zone = ZoneId.systemDefault()
    return remember(minute, zone, locale, pattern) { formatClock(minute, zone, locale, pattern) }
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
    TripKind(trip)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SpeedGauges(current, preferences.speedometer, trip, preferences.limitOnlyAbove)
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
        if (trip.ownRoute != null && !trip.paused) RoadClosedButton(trip.ownRoute, trip.closing, actions.closed)
        MuteButton(preferences.muted, onMute)
    }
    if (current != null && trip.lengthM != null) {
        LinearProgressIndicator(
            progress = { tripShare(trip.lengthM, current.remainingM) },
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
        )
    }
    if (current != null && !trip.paused) ChargeDriving(actions.electric)
    // Paused, with no signal or before a position confirms the place again, the time left is an
    // old one, and a demo arrives nowhere: nobody is sent an arrival time from it.
    val stale = trip.demo || trip.paused || trip.signalLost || current?.confident != true
    TripButtons(trip.paused, current?.timeLeftS?.takeUnless { stale }, actions)
    SkipStop(current?.stopsLeft?.takeIf { trip.canSkipStop }, trip.finding, actions.skipStop)
    MediaRow(preferences.musicButtons)
    MatcherRow(current, preferences.developer)
}

/** What the panel needs to know of the trip besides the position. */
@Immutable
internal data class TripView(
    val paused: Boolean,
    /** The length of the route, in meters, for the bar that fills as it is driven. */
    val lengthM: Double?,
    /** No usable position for a while, by the name to say it with: the speed held is an old one. */
    @param:StringRes val signalTitle: Int? = null,
    /** The route drives itself. Said on the panel, so a demo is never taken for the road. */
    val demo: Boolean = false,
    /** A stop can be left out: only on a road route, never on a line the driver brought. */
    val canSkipStop: Boolean = false,
    /** A drive with no route. */
    val freeDrive: Boolean = false,
    /** The way driven becomes a route when the drive ends. */
    val recording: Boolean = false,
    /** Whether the line followed is the driver's own, which is never replaced. Null when no line is followed. */
    val ownRoute: Boolean? = null,
    /** A way around a closed road is being looked for. */
    val closing: Boolean = false,
    /** The route is being worked out again, as with a stop left out. */
    val finding: Boolean = false,
) {
    val signalLost: Boolean get() = signalTitle != null
}

/** What an hour with its half of the day takes at a size read at a glance. */
private val WHOLE_CLOCK_WIDTH = 88.dp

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
    BoxWithConstraints {
        Text(
            text = rememberArrivalText(timeLeft, short = maxWidth < WHOLE_CLOCK_WIDTH * LocalDensity.current.fontScale),
            // Smaller where the row is narrow: an hour with its end cut off is a wrong one.
            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 26.sp, stepSize = 1.sp),
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            modifier = Modifier.semantics { contentDescription = spoken },
        )
    }
    Text(
        // It breaks between the two, never between a number and its unit.
        text = "${rememberDurationText(timeLeft).unbroken()} · ${distance.unbroken()}",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        // The distance is not lost when the letters are large.
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The speed, in a disc that turns red over the limit. Its text does not grow with the font
 * setting: it is a gauge with a fixed size, already larger than body text at its largest.
 */
@Composable
internal fun SpeedReadout(
    speedKph: Double?,
    speeding: Boolean,
    @StringRes signalTitle: Int?,
) {
    val units = LocalUnits.current
    // A dash for a speed nobody knows: the last one read is not the speed now.
    val speed = speedKph?.let { shownSpeed(it, units).toString() } ?: "\u2013"
    val unit = speedUnit(units)
    // Only a lost signal is named as one. A pause or a position not believed yet is not.
    val unknown = stringResource(signalTitle ?: R.string.speed_unknown)
    val spoken = if (speedKph == null) unknown else "$speed $unit"
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    Surface(
        shape = CircleShape,
        color = if (speeding) colors.error else colors.surfaceVariant,
        contentColor = if (speeding) colors.onError else colors.onSurfaceVariant,
        // A ring as well as the color: over the limit must show to an eye that sees no red.
        border = BorderStroke(SPEED_RING, colors.onError).takeIf { speeding },
        modifier = Modifier.size(SPEED_SIZE).clearAndSetSemantics { contentDescription = spoken },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            // The circle does not grow with the text size of the system, so neither do the two
            // lines in it, nor the room between them: a taller line would push the unit out.
            val digits = with(density) { SPEED_DIGITS.toSp() }
            val small = with(density) { SPEED_UNIT.toSp() }
            Text(speed, fontSize = digits, lineHeight = digits, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(unit, fontSize = small, lineHeight = small, maxLines = 1)
        }
    }
}

private const val OVER_LIMIT_SHOWN_S = 10.0

/** After a trip straight to a place: the way driven can be kept, to be followed line by line next time. */
@Composable
internal fun KeepDriven(
    driven: DrivenWay,
    keep: () -> Unit,
) {
    if (driven == DrivenWay.None) return
    if (driven == DrivenWay.Kept) {
        Text(
            text = stringResource(R.string.driven_kept),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    } else {
        // Shown without its action while the file is written, so a second tap keeps no second copy.
        OutlinedButton(
            onClick = keep,
            enabled = driven == DrivenWay.Offered,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(R.string.keep_driven), fontSize = 18.sp)
        }
    }
}

/** The end of a trip: that the driver arrived, and how far and how long the drive was. */
@Composable
internal fun ArrivedSummary(
    totals: TripTotals?,
    /** Null after a demo: nobody made that trip. */
    share: ((String) -> Unit)?,
    side: ArrivalSide? = null,
) {
    Text(stringResource(R.string.arrived), style = MaterialTheme.typography.headlineSmall)
    if (side != null) {
        val told = if (side == ArrivalSide.LEFT) R.string.arrived_on_left else R.string.arrived_on_right
        Text(stringResource(told), style = MaterialTheme.typography.titleMedium)
    }
    if (totals != null) {
        Text(
            text = "${rememberDistanceText(totals.distanceM)} · ${rememberElapsedText(totals.durationS)}",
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
        // A moment over the speed, as when overtaking, is not worth a line.
        if (totals.overLimitS >= OVER_LIMIT_SHOWN_S) {
            Text(
                text = stringResource(R.string.trip_over_speed, rememberElapsedText(totals.overLimitS)),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (share == null) return
        val message = stringResource(R.string.trip_message, rememberDistanceText(totals.distanceM), rememberElapsedText(totals.durationS))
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
 * The speed to show, or null when it is not known now: with no signal or a paused trip, and
 * while positions are refused or not believed yet, the last speed read is an old one.
 */
internal fun speedKnown(
    drive: DriveState,
    signalLost: Boolean,
): Double? = drive.speedKph.takeUnless { signalLost || !drive.confident }
