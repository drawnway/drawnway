package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.Entered
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.avoidedHere
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace

private val TARGET = 56.dp
private val LIST_HEIGHT = 260.dp

/** The refused places a way still goes through, said by name before it is driven. */
@Composable
internal fun StillEntered(entered: List<Entered>) {
    for (one in entered) Said(stringResource(R.string.route_still_enters, enteredName(one)), failed = true)
}

/** The name of a refused place, or what kind of place it is when it has none. */
@Composable
internal fun enteredName(entered: Entered): String =
    entered.name ?: stringResource(
        when (entered.kind) {
            ProblemKind.REFUSED_STREET -> R.string.avoided_unnamed_street
            ProblemKind.REFUSED_AREA -> R.string.avoided_unnamed_area
            else -> R.string.avoided_unnamed_spot
        },
    )

@Composable
private fun entryName(entry: RefusedEntry): String =
    entry.name ?: stringResource(
        when (entry.place) {
            is RefusedPlace.Street -> R.string.avoided_unnamed_street
            is RefusedPlace.Area -> R.string.avoided_unnamed_area
            is RefusedPlace.Spot -> R.string.avoided_unnamed_spot
        },
    )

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
    Column(Modifier.fillMaxWidth().heightIn(max = LIST_HEIGHT).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.avoided_here), style = MaterialTheme.typography.titleSmall)
        for (entry in entries) {
            val lifted = entry.id in state.lifted
            val name = entryName(entry)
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
    }
}
