package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.TripEntry
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private const val SHOWN_TRIPS = 5
private const val DAY_MS = 86_400_000L
private const val MINUTE_MS = 60_000L

/** The stretches of time the history is summed over, in days. */
private val SUMMED_DAYS = listOf(7, 30)

/** What was driven in a stretch of time. */
internal data class TripSum(
    val trips: Int,
    val meters: Double,
    val seconds: Double,
)

/** The trips that ended in the [days] before [nowMillis], summed. One from the future, as after the clock was set back, counts too. */
internal fun drivenIn(
    trips: List<TripEntry>,
    nowMillis: Long,
    days: Int,
): TripSum {
    val since = nowMillis - days * DAY_MS
    val recent = trips.filter { it.endedAtMillis >= since }
    return TripSum(recent.size, recent.sumOf { it.distanceM }, recent.sumOf { it.durationS })
}

/**
 * The sums worth a line each, by their days: a stretch with no trip says nothing, and neither
 * does a longer one that holds the same trips as the one before it.
 */
internal fun sumsToShow(
    trips: List<TripEntry>,
    nowMillis: Long,
): List<Pair<Int, TripSum>> =
    SUMMED_DAYS
        .map { days -> days to drivenIn(trips, nowMillis, days) }
        .filter { (_, sum) -> sum.trips > 0 }
        .distinctBy { (_, sum) -> sum.trips }

/** How many trips were driven and how far in all, then the latest ones. */
@Composable
internal fun TripsSection(
    trips: List<TripEntry>,
    onExport: () -> Unit,
    onClear: () -> Unit,
    onRemove: (Long) -> Unit,
    now: () -> Long = System::currentTimeMillis,
) {
    var clearing by rememberSaveable { mutableStateOf(false) }
    GroupTitle(stringResource(R.string.trips))
    if (trips.isEmpty()) {
        TripLine(stringResource(R.string.trips_none), null)
        return
    }
    val total = rememberDistanceText(totalMeters(trips))
    TripLine(pluralStringResource(R.plurals.trips_total, trips.size, trips.size, total), null)
    // A trip leaves the week it is summed in at the minute it ended, days later, and the menu
    // may be open then: the sums are worked out again as the minutes pass.
    val minute by produceState(now() / MINUTE_MS, now) {
        while (true) {
            delay(MINUTE_MS)
            value = now() / MINUTE_MS
        }
    }
    for ((days, sum) in remember(trips, minute) { sumsToShow(trips, now()) }) {
        val driven = "${rememberDistanceText(sum.meters)} · ${rememberElapsedText(sum.seconds)}"
        TripLine(pluralStringResource(R.plurals.trips_in_days, sum.trips, days, sum.trips, driven), null)
    }
    val locale = LocalResources.current.configuration.locales[0]
    for (trip in trips.take(SHOWN_TRIPS)) {
        val day = remember(trip.endedAtMillis, locale) { tripDay(trip.endedAtMillis, ZoneId.systemDefault(), locale) }
        val drive = "${rememberDistanceText(trip.distanceM)} · ${rememberElapsedText(trip.durationS)}"
        RemovableTrip(trip.name ?: day, if (trip.name == null) drive else "$day · $drive") { onRemove(trip.endedAtMillis) }
    }
    MenuRow(stringResource(R.string.trips_export), onClick = onExport)
    MenuRow(stringResource(R.string.trips_clear), onClick = { clearing = true })
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(stringResource(R.string.trips_clear_title)) },
            confirmButton = {
                TextButton(onClick = {
                    clearing = false
                    onClear()
                }) { Text(stringResource(R.string.trips_clear)) }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A trip of the list with the way to forget it, which asks first: it cannot be brought back. */
@Composable
private fun RemovableTrip(
    title: String,
    detail: String,
    onRemove: () -> Unit,
) {
    var asking by rememberSaveable(title, detail) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp)) {
        Box(Modifier.weight(1f)) { TripLine(title, detail) }
        IconButton(onClick = { asking = true }, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.stop_remove, title))
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.trip_delete_title)) },
            text = { Text("$title\n$detail") },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    onRemove()
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
internal fun TripLine(
    title: String,
    detail: String?,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Everything driven, in meters. */
internal fun totalMeters(trips: List<TripEntry>): Double = trips.sumOf { it.distanceM }

/** The day a trip ended, as the language writes a date. */
internal fun tripDay(
    endedAtMillis: Long,
    zone: ZoneId,
    locale: Locale,
): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(Instant.ofEpochMilli(endedAtMillis).atZone(zone))
