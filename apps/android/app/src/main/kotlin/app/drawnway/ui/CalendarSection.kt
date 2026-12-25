package app.drawnway.ui

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import app.drawnway.CalendarEvent
import app.drawnway.PlaceSearch
import app.drawnway.PlanTarget
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.FoundPlace
import app.drawnway.nav.RoadProblem

/**
 * The switch for the calendar, off until the driver turns it on, and the events it offers. The
 * permission is asked only then, after it is said what is read.
 */
@Composable
internal fun CalendarSection(
    preferences: Preferences,
    actions: PlannedActions,
    change: ((Preferences) -> Preferences) -> Unit,
    onPlan: (PlanDraft) -> Unit,
) {
    val context = LocalContext.current
    var explaining by rememberSaveable { mutableStateOf(false) }
    var refused by rememberSaveable { mutableStateOf(false) }
    var searching by remember { mutableStateOf<CalendarEvent?>(null) }
    val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refused = !granted
            change { it.copy(calendarDrives = granted) }
        }
    // Without the permission, taken back in the system settings, the switch shows off.
    val on = preferences.calendarDrives && allowed
    SwitchRow(stringResource(R.string.calendar_switch), on) { wanted ->
        if (wanted && !allowed) explaining = true else change { it.copy(calendarDrives = wanted) }
    }
    if (refused && !allowed) RefusedPermission(stringResource(R.string.calendar_refused))
    if (on) EventList(actions) { searching = it }
    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text(stringResource(R.string.calendar_switch)) },
            text = { Text(stringResource(R.string.calendar_explain)) },
            confirmButton = {
                TextButton(onClick = {
                    explaining = false
                    ask.launch(Manifest.permission.READ_CALENDAR)
                }) { Text(stringResource(R.string.calendar_continue)) }
            },
            dismissButton = { TextButton(onClick = { explaining = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    searching?.let { event ->
        EventPlaceDialog(event, actions, onDismiss = { searching = null }) { place ->
            searching = null
            onPlan(PlanDraft(PlanTarget(event.title.ifEmpty { place.name }, point = place.point), event.beginMillis))
        }
    }
}

@Composable
private fun EventList(
    actions: PlannedActions,
    onPick: (CalendarEvent) -> Unit,
) {
    val events by produceState<List<CalendarEvent>?>(null, actions) { value = actions.events() }
    val context = LocalContext.current
    val shown = events ?: return
    if (shown.isEmpty()) TripLine(stringResource(R.string.calendar_none), null)
    for (event in shown) {
        val format = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
        val at = DateUtils.formatDateTime(context, event.beginMillis, format)
        TripLine(event.title.ifEmpty { event.location }, "$at · ${event.location}")
        TextButton(onClick = { onPick(event) }) { Text(stringResource(R.string.calendar_plan)) }
    }
}

/** The places the search finds for what an event says. The search starts with the tap that opened this. */
@Composable
private fun EventPlaceDialog(
    event: CalendarEvent,
    actions: PlannedActions,
    onDismiss: () -> Unit,
    onPick: (FoundPlace) -> Unit,
) {
    var tries by remember { mutableIntStateOf(0) }
    val search by produceState<PlaceSearch?>(null, event, tries) {
        value = null
        value = actions.find(event.location)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(event.location) },
        text = {
            ScrollingColumn {
                when (val answer = search) {
                    null -> {
                        CircularProgressIndicator()
                    }

                    is PlaceSearch.Failed -> {
                        val nothing = answer.problem == RoadProblem.Nothing
                        Text(stringResource(if (nothing) R.string.calendar_not_found else R.string.error_road_service))
                        if (!nothing) TextButton(onClick = { tries++ }) { Text(stringResource(R.string.nearby_retry)) }
                    }

                    is PlaceSearch.Found -> {
                        if (answer.places.isEmpty()) Text(stringResource(R.string.calendar_not_found))
                        for (place in answer.places) {
                            MenuRow(listOf(place.name, place.detail).filter(String::isNotBlank).joinToString(", ")) { onPick(place) }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
