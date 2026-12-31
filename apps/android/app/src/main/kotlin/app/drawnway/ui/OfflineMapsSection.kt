package app.drawnway.ui

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.KeptEntry
import app.drawnway.Note
import app.drawnway.OfflineArea
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.keptEntries
import app.drawnway.region.RegionRow

/** What the menu can do with the maps kept on the device. */
class OfflineActions(
    /** Downloads the part of the map on screen. */
    val downloadArea: () -> Unit,
    /** Downloads the next part of the map along the route that is open. */
    val downloadRoute: () -> Unit,
    /** Deletes the parts with these ids: an area, or all of one route. */
    val delete: (List<Long>) -> Unit,
    /** Downloads the parts with these ids again, for the map as it is now. */
    val again: (List<Long>) -> Unit,
    /** Stops the download under way. */
    val cancel: () -> Unit,
    /** The regions kept whole, for routes and searches with no network. */
    val regions: RegionActions,
)

/** Whether the map on screen is drawn from a region kept on the device. */
@Composable
internal fun OfflineActions.drawsMap(): Boolean =
    regions.state
        .collectAsStateWithLifecycle()
        .value.drawsMap

/** Whether the device has no map at all: a region kept whole counts as much as a part. */
internal fun nothingKept(
    maps: List<OfflineArea>,
    regions: List<RegionRow>,
): Boolean = maps.isEmpty() && regions.none { it.keptBytes > 0 }

/** How the last download asked for is going: the [share] done while it runs, then what came of it. */
internal data class PartNews(
    val share: Float? = null,
    @StringRes val words: Int? = null,
    val failed: Boolean = false,
)

internal fun UiState.partNews(): PartNews {
    val wrong = problem?.takeIf { it.isOfMaps }
    val kept = note?.takeIf { it == Note.MapSaved || it == Note.MapKept || it == Note.MapKeptPartly }
    return PartNews(mapDownload, wrong?.let(::mapProblemText) ?: kept?.let(::noteText), failed = wrong != null)
}

/** The parts of the map kept on the device, and the ways to keep more. */
@Composable
internal fun OfflineMapsSection(
    maps: List<OfflineArea>,
    hasRoute: Boolean,
    actions: OfflineActions,
    news: PartNews,
) {
    GroupTitle(stringResource(R.string.map_parts))
    WholeScreenRow(stringResource(R.string.offline_download_area), actions.downloadArea)
    if (hasRoute) WholeScreenRow(stringResource(R.string.offline_keep_route), actions.downloadRoute)
    PartNewsRows(news, actions.cancel)
    val regions by actions.regions.state.collectAsStateWithLifecycle()
    if (nothingKept(maps, regions.rows)) TripLine(stringResource(R.string.offline_none), null)
    if (maps.isEmpty()) return
    val context = LocalContext.current
    // A map deleted by a slip costs the shared map server a whole download again, so it asks.
    var leaving by remember { mutableStateOf<KeptEntry?>(null) }
    leaving?.let { map ->
        DeleteMapDialog(
            name = map.name.ifBlank { stringResource(R.string.offline_area) },
            onConfirm = {
                actions.delete(map.ids)
                leaving = null
            },
            onDismiss = { leaving = null },
        )
    }
    for (map in keptEntries(maps)) {
        val name = map.name.ifBlank { stringResource(R.string.offline_area) }
        val delete = stringResource(R.string.offline_delete, name)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "$name · ${Formatter.formatShortFileSize(context, map.bytes)}",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (map.outdated) {
                    Text(
                        text = stringResource(R.string.offline_outdated),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { actions.again(map.ids) },
                        enabled = news.share == null,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.offline_again)) }
                }
            }
            TextButton(
                onClick = { leaving = map },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = delete },
            ) { Text(stringResource(R.string.delete)) }
        }
    }
}

/** Under the button that asked, for the map and its own notices are behind the menu. */
@Composable
private fun PartNewsRows(
    news: PartNews,
    onCancel: () -> Unit,
) {
    // The button may be the last thing on the screen: without this the tap seems to do nothing.
    val asker = remember { BringIntoViewRequester() }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(news.share != null, news.words) {
        if (!first && news != PartNews()) asker.bringIntoView()
        first = false
    }
    val rows = Modifier.fillMaxWidth().bringIntoViewRequester(asker).padding(horizontal = 24.dp)
    Column(rows.semantics { liveRegion = LiveRegionMode.Polite }) {
        if (news.share != null) {
            Text(stringResource(R.string.map_downloading), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { news.share }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        }
        if (news.words != null) {
            val color = if (news.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            Text(stringResource(news.words), color = color, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun DeleteMapDialog(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(R.string.offline_delete_ask, name)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
