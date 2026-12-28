package app.drawnway.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.CalendarEvent
import app.drawnway.PlaceSearch
import app.drawnway.PlanTarget
import app.drawnway.PlannedDrive
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.planOpening
import kotlinx.coroutines.flow.StateFlow

/** What the planned drives can be asked. */
class PlannedActions(
    val plans: StateFlow<List<PlannedDrive>>,
    /** Keeps a plan and sets its alarm. False when it cannot be kept. */
    val add: (PlannedDrive) -> Boolean,
    val delete: (String) -> Unit,
    /** Puts away the route on the screen, for a place asked for here to take its stead. */
    val makeRoom: () -> Unit,
    /** The saved places and routes. */
    val targets: () -> List<PlanTarget>,
    /** How long the drive from here to a place takes. Asks the route service. */
    val driveSeconds: suspend (Point) -> Long?,
    /** Looks for the place an event names. */
    val find: suspend (String) -> PlaceSearch,
    /** The events of the calendar a drive can be planned to. */
    val events: suspend () -> List<CalendarEvent>,
)

/** The planned drives, the way to plan one, and the events of the calendar when those are on. */
@Composable
internal fun PlannedSection(
    preferences: Preferences,
    actions: PlannedActions,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val plans by actions.plans.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    var planning by remember { mutableStateOf<PlanDraft?>(null) }
    val context = LocalContext.current
    val wholeScreen = LocalWholeScreen.current
    if (plans.isEmpty()) TripLine(stringResource(R.string.planned_none), null)
    for (plan in plans) {
        val format = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
        val leave = stringResource(R.string.planned_leave_at, DateUtils.formatDateTime(context, plan.leaveAtMillis, format))
        TripLine(plan.title, leave)
        // The text of the buttons starts where the lines above them do.
        Row(Modifier.padding(horizontal = 12.dp)) {
            TextButton(onClick = {
                wholeScreen {
                    if (plan.point != null) actions.makeRoom()
                    context.startActivity(planOpening(context, plan))
                }
            }) {
                Text(stringResource(R.string.planned_open))
            }
            TextButton(onClick = { actions.delete(plan.id) }) { Text(stringResource(R.string.planned_delete)) }
        }
    }
    MenuRow(stringResource(R.string.planned_new), onClick = { picking = true })
    CalendarSection(preferences, actions, change) { planning = it }
    if (picking) {
        TargetDialog(actions.targets(), onDismiss = { picking = false }) { target ->
            picking = false
            planning = PlanDraft(target)
        }
    }
    planning?.let { draft -> PlanDialog(draft, actions, onClose = { planning = null }) }
}

/** The saved places and routes to pick one of. */
@Composable
private fun TargetDialog(
    targets: List<PlanTarget>,
    onDismiss: () -> Unit,
    onPick: (PlanTarget) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.planned_new)) },
        text = {
            ScrollingColumn {
                if (targets.isEmpty()) Text(stringResource(R.string.planned_no_targets))
                for (target in targets) MenuRow(target.title, onClick = { onPick(target) })
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
