package app.drawnway.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.FoundPlace
import app.drawnway.core.OwnAlert
import app.drawnway.core.Point
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private const val GPX_NAME = "drawnway-alerts.gpx"
private const val GPX_TYPE = "application/gpx+xml"

/** The switch of the driver's marks, and what can be done with them. */
@Composable
internal fun OwnAlertSection(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val own = LocalOwnAlerts.current
    var listed by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    SwitchRow(stringResource(R.string.own_alerts_switch), preferences.myAlerts) { on -> change { it.copy(myAlerts = on) } }
    Note(stringResource(R.string.own_alerts_note))
    if (own.alerts.isNotEmpty()) {
        MenuRow(stringResource(R.string.own_alerts_list, own.alerts.size)) { listed = true }
    }
    OwnAlertFiles()
    if (own.alerts.isNotEmpty()) {
        MenuRow(stringResource(R.string.own_alerts_delete_all)) { deleting = true }
    }
    if (listed) OwnAlertList(own.alerts, own.actions.delete) { listed = false }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            text = { Text(stringResource(R.string.own_alerts_delete_all_ask)) },
            confirmButton = {
                TextButton(onClick = {
                    own.actions.deleteAll()
                    deleting = false
                }) { Text(stringResource(R.string.own_alerts_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.own_alerts_keep)) } },
        )
    }
}

/** The marks to a GPX file and back, through the system's file picker. */
@Composable
private fun OwnAlertFiles() {
    val own = LocalOwnAlerts.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by rememberSaveable { mutableStateOf<Int?>(null) }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(GPX_TYPE)) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val done = onDisk { context.contentResolver.openOutputStream(uri, "wt")?.use(own.actions.write) != null }
                failed = R.string.own_alerts_not_saved.takeUnless { done }
            }
        }
    val open =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val done = onDisk { context.contentResolver.openInputStream(uri)?.use(own.actions.read) == true }
                failed = R.string.own_alerts_refused.takeUnless { done }
            }
        }
    if (own.alerts.isNotEmpty()) {
        MenuRow(stringResource(R.string.own_alerts_export)) { save.launch(GPX_NAME) }
    }
    // Few file apps know the type of a GPX file.
    MenuRow(stringResource(R.string.own_alerts_import)) { open.launch(arrayOf("*/*")) }
    failed?.let { Note(stringResource(it), MaterialTheme.colorScheme.error) }
}

/** False when the file the driver picked cannot be opened, read or written. Its app can fail with any exception. */
@Suppress("TooGenericExceptionCaught")
private suspend fun onDisk(work: () -> Boolean): Boolean =
    withContext(Dispatchers.IO) {
        try {
            work()
        } catch (expected: IOException) {
            false
        } catch (expected: RuntimeException) {
            false
        }
    }

@Composable
private fun OwnAlertList(
    alerts: List<OwnAlert>,
    delete: (ULong) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.own_alerts_done)) } },
        title = { Text(stringResource(R.string.own_alerts_switch)) },
        text = {
            LazyColumn {
                // The newest first: it is the one most likely marked by mistake.
                items(alerts.asReversed(), key = { it.id.toLong() }) { alert -> OwnAlertRow(alert, delete) }
            }
        },
    )
}

/** The street and the day of a mark. Its coordinates stand for a street nobody knew. */
internal fun ownAlertDetail(
    alert: OwnAlert,
    locale: Locale,
): String {
    val place = alert.street ?: String.format(Locale.ROOT, "%.5f, %.5f", alert.lat, alert.lng)
    val written = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    val day = alert.madeDay?.let { written.format(LocalDate.ofEpochDay(it)) }
    return listOfNotNull(place, day).joinToString(" · ")
}

@Composable
private fun OwnAlertRow(
    alert: OwnAlert,
    delete: (ULong) -> Unit,
) {
    val wholeScreen = LocalWholeScreen.current
    val showPlace = LocalShowPlace.current
    val kind = stringResource(alert.kind.label)
    val locale = LocalResources.current.configuration.locales[0]
    // The card of the place says the street, looked up only for the mark tapped.
    val show = { wholeScreen { showPlace(FoundPlace(name = kind, detail = "", point = Point(alert.lat, alert.lng))) } }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Column(Modifier.weight(1f).clickable(onClickLabel = stringResource(R.string.show_on_map), onClick = show)) {
            Text(kind, style = MaterialTheme.typography.bodyLarge)
            Text(
                ownAlertDetail(alert, locale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { delete(alert.id) }, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.own_alerts_delete))
        }
    }
}
