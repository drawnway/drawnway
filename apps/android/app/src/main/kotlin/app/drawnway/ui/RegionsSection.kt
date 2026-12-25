package app.drawnway.ui

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.region.RegionProblem
import app.drawnway.region.RegionRow
import app.drawnway.region.RegionStatus
import app.drawnway.region.RegionsState
import app.drawnway.region.downloadBytes
import app.drawnway.region.missing
import app.drawnway.region.wanted
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

/** What the menu can do with the regions kept whole. */
class RegionActions(
    val state: StateFlow<RegionsState>,
    /** Asks for the published list again. */
    val refresh: () -> Unit,
    /** Brings a region: its id, whether on Wi-Fi only, and whether with its map. */
    val download: (String, Boolean, Boolean) -> Unit,
    /** Brings what is missing of a country, with the same two choices. */
    val downloadAll: (String, Boolean, Boolean) -> Unit,
    val pause: (String) -> Unit,
    val delete: (String) -> Unit,
    /** The region a point of the map is in. */
    val at: (Point) -> String?,
    /** The lines around each region, to draw them. */
    val outlines: suspend () -> Map<String, List<List<Point>>>,
)

/** The regions that can be kept whole, for routes, searches and the map with no network. */
@Composable
internal fun RegionsSection(
    preferences: Preferences,
    actions: RegionActions,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val state by actions.state.collectAsStateWithLifecycle()
    LaunchedEffect(actions) { actions.refresh() }
    var leaving by remember { mutableStateOf<RegionRow?>(null) }
    leaving?.let { row ->
        DeleteMapDialog(
            name = row.entry.name,
            onConfirm = {
                actions.delete(row.entry.id)
                leaving = null
            },
            onDismiss = { leaving = null },
        )
    }
    GroupTitle(stringResource(R.string.regions_title))
    TripLine(stringResource(R.string.regions_intro), null)
    TripLine(stringResource(R.string.regions_credit), null)
    SwitchRow(stringResource(R.string.regions_wifi), preferences.regionsOnWifi) { on ->
        change { it.copy(regionsOnWifi = on) }
        if (!on) state.rows.filter(RegionRow::waitsForWifi).forEach { actions.download(it.entry.id, false, it.bringsMap ?: true) }
    }
    SwitchRow(stringResource(R.string.regions_map), preferences.regionsWithMap) { on -> change { it.copy(regionsWithMap = on) } }
    SwitchRow(stringResource(R.string.regions_updated), preferences.regionsUpdated) { on -> change { it.copy(regionsUpdated = on) } }
    if (state.loading &&
        state.rows.isEmpty()
    ) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp))
    }
    if (state.unreachable) {
        TripLine(stringResource(R.string.regions_unreachable), null)
        MenuRow(stringResource(R.string.regions_retry), actions.refresh)
    }
    val (near, others) = state.rows.partition(RegionRow::isAtHand)
    val line: @Composable (RegionRow) -> Unit = { row -> RegionLine(row, preferences, actions, onDelete = { leaving = row }) }
    for (row in near) key(row.entry.id) { line(row) }
    if (state.rows.size > 1) RegionPickerRow(state.rows, actions, line)
    for ((country, rows) in others.groupBy {
        it.entry.country
    }) {
        key(country) { CountryRows(country, rows, state.rows, preferences, actions, line) }
    }
}

/** Asked for on Wi-Fi only. One already kept may be renewing itself, which never leaves Wi-Fi. */
internal fun RegionRow.waitsForWifi(): Boolean = keptBytes == 0L && (status as? RegionStatus.Waiting)?.forWifi == true

/** What concerns the driver now: where they are, what is kept, and what is on its way or was stopped. */
internal fun RegionRow.isAtHand(): Boolean = here || keptBytes > 0 || status != RegionStatus.Absent

@Composable
private fun RegionLine(
    row: RegionRow,
    preferences: Preferences,
    actions: RegionActions,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val name = row.entry.name
    val total = row.entry.wanted(row.bringsMap ?: preferences.regionsWithMap).downloadBytes()
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp)) {
        Text(
            text = if (row.here) "$name · ${stringResource(R.string.region_here)}" else name,
            style = MaterialTheme.typography.bodyLarge,
        )
        for (line in linesOf(row, preferences, context)) {
            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        (row.status as? RegionStatus.Getting)?.let { getting ->
            LinearProgressIndicator(
                progress = { (getting.done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp),
            )
        }
        row.entry.coverage?.let { KnownThere(it, name) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.End)) {
            if (row.keptBytes > 0 || row.status is RegionStatus.Paused || row.status is RegionStatus.Failed) {
                Act(stringResource(R.string.delete), name, onDelete)
            }
            when (row.status) {
                is RegionStatus.Getting, is RegionStatus.Waiting -> {
                    Act(stringResource(R.string.region_pause), name) { actions.pause(row.entry.id) }
                }

                else -> {
                    bringLabel(row, preferences.regionsWithMap)?.let { label ->
                        Act(stringResource(label), name) {
                            actions.download(row.entry.id, preferences.regionsOnWifi, preferences.regionsWithMap)
                        }
                    }
                }
            }
        }
    }
}

/** The word on the button that brings a region, or null when there is nothing more to bring. */
internal fun bringLabel(
    row: RegionRow,
    withMap: Boolean,
): Int? =
    when {
        row.status is RegionStatus.Paused -> R.string.region_resume
        row.outdated -> R.string.region_update
        row.status == RegionStatus.Ready -> R.string.region_add_map.takeIf { withMap && row.withoutMap }
        else -> R.string.region_download
    }

@Composable
private fun linesOf(
    row: RegionRow,
    preferences: Preferences,
    context: Context,
): List<String> {
    val wanted = row.entry.wanted(row.bringsMap ?: preferences.regionsWithMap)
    val total = Formatter.formatShortFileSize(context, wanted.downloadBytes())
    val unpacked = Formatter.formatShortFileSize(context, wanted.files.sumOf { it.unpacked.toLong() })
    val status =
        when (val status = row.status) {
            RegionStatus.Absent -> {
                stringResource(R.string.region_size, total, unpacked)
            }

            is RegionStatus.Waiting -> {
                stringResource(if (status.forWifi) R.string.region_waiting_wifi else R.string.region_waiting)
            }

            is RegionStatus.Getting -> {
                stringResource(R.string.region_progress, Formatter.formatShortFileSize(context, status.done), total)
            }

            is RegionStatus.Paused -> {
                stringResource(R.string.region_paused, Formatter.formatShortFileSize(context, status.done), total)
            }

            is RegionStatus.Failed -> {
                problemText(status.problem, unpacked)
            }

            RegionStatus.Ready -> {
                stringResource(R.string.region_ready, Formatter.formatShortFileSize(context, row.keptBytes))
            }
        }
    return listOfNotNull(
        status,
        stringResource(R.string.region_made, regionDay(row.made, LocalLocale.current.platformLocale)),
        stringResource(R.string.region_outdated).takeIf { row.outdated },
        stringResource(R.string.region_no_map).takeIf { row.withoutMap },
    )
}

/** The day the data of a region was made, as the language writes a date. */
internal fun regionDay(
    made: String,
    locale: Locale,
): String =
    try {
        LocalDate.parse(made).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    } catch (_: DateTimeParseException) {
        // The list comes from outside. A day it writes badly is shown as it came.
        made
    }

@Composable
private fun problemText(
    problem: RegionProblem,
    needed: String,
): String =
    when (problem) {
        RegionProblem.NoSpace -> stringResource(R.string.region_space, needed)
        RegionProblem.Broken -> stringResource(R.string.region_broken)
        RegionProblem.Network -> stringResource(R.string.region_network)
    }

/** A button of a region. A screen reader hears of which one, as every region has the same words. */
@Composable
private fun Act(
    label: String,
    region: String,
    onClick: () -> Unit,
) {
    val spoken = stringResource(R.string.region_do, region, label)
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken },
    ) { Text(label) }
}
