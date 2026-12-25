package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.AvoidCost
import app.drawnway.Entered
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.UiState
import app.drawnway.avoidedHere
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.kind

private val TARGET = 56.dp

/** The nearest ones. A longer list would leave no room for the map of the way itself. */
private const val FEW = 2

/** The refused places a way still goes through, said by name before it is driven. */
@Composable
internal fun StillEntered(entered: List<Entered>) {
    for (one in entered) Said(stringResource(R.string.route_still_enters, enteredName(one)), failed = true)
}

/** The name of a refused place, or what kind of place it is when it has none. */
@Composable
internal fun enteredName(entered: Entered): String =
    placeName(entered.name, entered.refused) ?: stringResource(
        when (entered.kind) {
            ProblemKind.REFUSED_STREET -> R.string.avoided_unnamed_street
            ProblemKind.REFUSED_AREA -> R.string.avoided_unnamed_area
            else -> R.string.avoided_unnamed_spot
        },
    )

/** The [name] a place has, else what the list calls its entry [refused]. Null when neither is known. */
@Composable
internal fun placeName(
    name: String?,
    refused: UInt?,
): String? {
    if (name != null || refused == null) return name
    val entries = LocalRefused.current.entries
    val entry = entries.find { it.id == refused } ?: return null
    return shownName(entry, entries.filter { it.place.kind() == entry.place.kind() })
}

/** What is always avoided and matters to this route, each with a way to let it through for this trip. */
@Composable
internal fun AvoidedHereRows(
    state: UiState,
    way: List<Point>,
    entered: Set<UInt>,
    lift: (UInt, Boolean) -> Unit,
) {
    val entries = remember(state.refused, state.lifted, way, entered) { state.avoidedHere(way, entered) }
    if (entries.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = if (all || entries.size == FEW + 1) entries else entries.take(FEW)
    Column(Modifier.fillMaxWidth().listInPanel()) {
        Text(stringResource(R.string.avoided_here), style = MaterialTheme.typography.titleSmall)
        for (entry in shown) {
            val lifted = entry.id in state.lifted
            val name = shownName(entry, state.refused.filter { it.place.kind() == entry.place.kind() })
            val label = stringResource(if (lifted) R.string.avoided_again else R.string.avoided_lift)
            val spoken = stringResource(R.string.avoided_action_label, label, name)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { lift(entry.id, !lifted) },
                    modifier = Modifier.heightIn(min = TARGET).semantics { contentDescription = spoken },
                ) { Text(label) }
            }
        }
        if (shown.size < entries.size) {
            TextButton(onClick = { all = true }, modifier = Modifier.heightIn(min = TARGET)) {
                Text(stringResource(R.string.avoided_more, entries.size - shown.size))
            }
        }
    }
}

/** What keeping off the list costs, under what is kept off. */
@Composable
internal fun AvoidCostRow(cost: AvoidCost?) {
    if (cost == null) return
    val time = rememberDurationText(cost.seconds).takeIf { cost.seconds > 0.0 }
    val length = rememberDistanceText(cost.meters).takeIf { cost.meters > 0.0 }
    Text(
        stringResource(R.string.avoided_cost, listOfNotNull(time, length).joinToString(" · ")),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Asks before a route ends on what the driver always avoids. Nothing is let through without a yes. */
@Composable
internal fun EndsDialog(
    ends: List<Entered>,
    actions: RoadActions,
) {
    if (ends.isEmpty()) return
    val names = ends.map { enteredName(it) }.joinToString(", ")
    AlertDialog(
        onDismissRequest = { actions.answerEnds(false) },
        title = { Text(stringResource(R.string.ends_title)) },
        text = { Text(stringResource(R.string.ends_text, names)) },
        confirmButton = {
            TextButton({ actions.answerEnds(true) }, Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.avoided_lift)) }
        },
        dismissButton = {
            TextButton({ actions.answerEnds(false) }, Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.ends_keep)) }
        },
    )
}
