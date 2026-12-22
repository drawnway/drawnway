package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.TripEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private const val SHOWN_TRIPS = 5

/** How many trips were driven and how far in all, then the latest ones. */
@Composable
internal fun TripsSection(
    trips: List<TripEntry>,
    onExport: () -> Unit,
    onClear: () -> Unit,
) {
    var clearing by rememberSaveable { mutableStateOf(false) }
    GroupTitle(stringResource(R.string.trips))
    if (trips.isEmpty()) {
        TripLine(stringResource(R.string.trips_none), null)
        return
    }
    val total = rememberDistanceText(totalMeters(trips))
    TripLine(pluralStringResource(R.plurals.trips_total, trips.size, trips.size, total), null)
    val locale = LocalResources.current.configuration.locales[0]
    for (trip in trips.take(SHOWN_TRIPS)) {
        val day = remember(trip.endedAtMillis, locale) { tripDay(trip.endedAtMillis, ZoneId.systemDefault(), locale) }
        val drive = "${rememberDistanceText(trip.distanceM)} · ${rememberDurationText(trip.durationS)}"
        TripLine(trip.name ?: day, if (trip.name == null) drive else "$day · $drive")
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
