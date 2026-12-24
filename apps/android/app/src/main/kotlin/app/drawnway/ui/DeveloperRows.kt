package app.drawnway.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.drawnway.Developer
import app.drawnway.R
import app.drawnway.RecordedFix
import app.drawnway.RecordingActions
import app.drawnway.TRIM_M
import app.drawnway.core.DriveState
import app.drawnway.sharedText
import app.drawnway.sketchOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

private const val TAG = "DeveloperRows"
private const val SHARED_DRIVE = "shared/drawnway-drive.csv"

/** For whoever looks for a fault: what the app makes of each position, and a recording to attach to a report. */
@Composable
internal fun DeveloperRows(
    developer: Developer,
    actions: MenuActions,
) {
    var looking by rememberSaveable { mutableStateOf(false) }
    val edit = { next: (Developer) -> Developer -> actions.change { it.copy(developer = next(it.developer)) } }
    GroupTitle(stringResource(R.string.developer_title))
    SwitchRow(stringResource(R.string.developer_matcher), developer.matcher) { on -> edit { it.copy(matcher = on) } }
    SwitchRow(stringResource(R.string.developer_record), developer.records) { on -> edit { it.copy(records = on) } }
    Note(stringResource(R.string.developer_record_note))
    MenuRow(stringResource(R.string.developer_look), onClick = { looking = true })
    if (looking) RecordingDialog(actions.recording, onDismiss = { looking = false })
}

/** Exactly what would be shared, before it is: its shape, how much there is, and each line of the file. */
@Composable
private fun RecordingDialog(
    actions: RecordingActions,
    onDismiss: () -> Unit,
) {
    val fixes by produceState<List<RecordedFix>?>(null) { value = actions.read() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown = fixes
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.developer_look)) },
        text = {
            when {
                shown == null -> Unit
                shown.isEmpty() -> Text(stringResource(R.string.developer_none, rememberDistanceText(TRIM_M)))
                else -> RecordingContent(shown)
            }
        },
        confirmButton = {
            if (shown.isNullOrEmpty()) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            } else {
                TextButton(onClick = { scope.launch { context.shareDrive(shown) } }) { Text(stringResource(R.string.share)) }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    actions.delete()
                    onDismiss()
                },
            ) { Text(stringResource(R.string.developer_delete)) }
        },
    )
}

@Composable
private fun RecordingContent(fixes: List<RecordedFix>) {
    val sketch = remember(fixes) { sketchOf(fixes.map { it.point }) }
    val lines = remember(fixes) { fixes.sharedText().trimEnd().lines() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        RouteSketch(sketch, Modifier.size(120.dp))
        Text(pluralStringResource(R.plurals.developer_positions, fixes.size, fixes.size))
        Text(stringResource(R.string.developer_trimmed, rememberDistanceText(TRIM_M)))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
            items(lines) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}

private suspend fun Context.shareDrive(fixes: List<RecordedFix>) {
    val file = File(cacheDir, SHARED_DRIVE)
    try {
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            file.writeText(fixes.sharedText())
        }
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("text/csv")
                .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this, "$packageName.files", file))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    } catch (e: IOException) {
        Log.w(TAG, "The recording could not be shared (${e.javaClass.simpleName})")
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No app takes the recording (${e.javaClass.simpleName})")
    }
}

/** What the app makes of the last position, in the names of the code. Not translated: it is read next to it. */
@Composable
internal fun MatcherRow(
    current: DriveState?,
    developer: Developer,
) {
    if (!developer.showsMatcher || current == null) return
    Text(matcherText(current), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

internal fun matcherText(state: DriveState): String =
    with(state) {
        val off = offRouteByM?.let { String.format(Locale.ROOT, "%.0f m", it) } ?: "-"
        val toward = turnTowardDeg?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "-"
        val first = String.format(Locale.ROOT, "%.6f,%.6f bearing %.0f speed %.1f km/h", position.lat, position.lng, bearingDeg, speedKph)
        val second = String.format(Locale.ROOT, "left %.0f m stops %d confident %b", remainingM, stopsLeft.toInt(), confident)
        "$first\n$second\noff route $offRoute by $off toward $toward way back $wayBack"
    }
