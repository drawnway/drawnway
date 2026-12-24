package app.drawnway.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.KeptEntry
import app.drawnway.OfflineArea
import app.drawnway.R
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

/** The parts of the map kept on the device, and the ways to keep more. */
@Composable
internal fun OfflineMapsSection(
    maps: List<OfflineArea>,
    hasRoute: Boolean,
    actions: OfflineActions,
    onDownload: () -> Unit,
) {
    GroupTitle(stringResource(R.string.map_parts))
    WholeScreenRow(stringResource(R.string.offline_download_area)) {
        actions.downloadArea()
        onDownload()
    }
    if (hasRoute) {
        WholeScreenRow(stringResource(R.string.offline_keep_route)) {
            actions.downloadRoute()
            onDownload()
        }
    }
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
                }
            }
            TextButton(
                onClick = { leaving = map },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = delete },
            ) { Text(stringResource(R.string.delete)) }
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
