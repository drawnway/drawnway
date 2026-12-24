package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.UnitSystem
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.TourEnd
import app.drawnway.core.planOrder
import app.drawnway.lengthMeters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val METERS_A_MILE = 1609.344
private val LOOP_LENGTHS = listOf(10, 25, 50, 100, 200)

/** An order of the points and how long the way is in it, in a straight line from each to the next. */
private class Tour(
    val order: List<Int>,
    val meters: Double,
)

/** A better order for the points, for each way the route may end. Nothing changes until it is accepted. */
@Composable
internal fun OrderDialog(
    points: List<Point>,
    onDismiss: () -> Unit,
    onAccept: (order: List<Int>, back: Boolean) -> Unit,
) {
    var end by rememberSaveable { mutableStateOf(TourEnd.LAST) }
    val tour by produceState<Tour?>(null, points, end) {
        value = null
        value = withContext(Dispatchers.Default) { tourOf(points, end) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plan_order)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                ChoiceRow(stringResource(R.string.plan_order_ends), end == TourEnd.LAST) { end = TourEnd.LAST }
                ChoiceRow(stringResource(R.string.plan_order_start), end == TourEnd.ANY) { end = TourEnd.ANY }
                ChoiceRow(stringResource(R.string.plan_order_round), end == TourEnd.START) { end = TourEnd.START }
                val now = rememberDistanceText(straight(points, points.indices.toList(), end))
                val then = rememberDistanceText(tour?.meters ?: 0.0)
                val result =
                    when {
                        tour == null -> ""
                        tour?.order == points.indices.toList() -> stringResource(R.string.plan_order_best)
                        else -> stringResource(R.string.plan_order_change, now, then)
                    }
                Text(result, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { tour?.let { onAccept(it.order, end == TourEnd.START) } },
                enabled = tour != null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.plan_order_use)) }
        },
        dismissButton = { CancelButton(onDismiss) },
    )
}

private fun tourOf(
    points: List<Point>,
    end: TourEnd,
): Tour? =
    try {
        // A route that already comes back keeps its end, which is its start.
        val wanted = if (end == TourEnd.START && points.first() == points.last()) TourEnd.LAST else end
        val order = planOrder(points, wanted).map { it.toInt() }
        Tour(order, straight(points, order, end))
    } catch (_: CoreException) {
        null
    }

private fun straight(
    points: List<Point>,
    order: List<Int>,
    end: TourEnd,
): Double {
    val way = order.map(points::get)
    return lengthMeters(if (end == TourEnd.START) way + way.take(1) else way)
}

/** How long a round trip is to be. */
@Composable
internal fun LoopDialog(
    onDismiss: () -> Unit,
    onAccept: (meters: Double) -> Unit,
) {
    val unit = if (LocalUnits.current == UnitSystem.Imperial) METERS_A_MILE else 1_000.0
    var length by rememberSaveable { mutableStateOf(LOOP_LENGTHS[1]) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plan_loop)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(stringResource(R.string.plan_loop_help))
                for (choice in LOOP_LENGTHS) ChoiceRow(rememberDistanceText(choice * unit), length == choice) { length = choice }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAccept(length * unit) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.plan_loop_make))
            }
        },
        dismissButton = { CancelButton(onDismiss) },
    )
}

@Composable
internal fun ChoiceRow(
    label: String,
    chosen: Boolean,
    onChoose: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = chosen, role = Role.RadioButton, onClick = onChoose),
    ) {
        RadioButton(selected = chosen, onClick = null)
        Text(label, Modifier.padding(start = 12.dp))
    }
}

@Composable
internal fun CancelButton(onDismiss: () -> Unit) {
    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
}

@Composable
internal fun DiscardDialog(
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.draw_discard)) },
        confirmButton = {
            TextButton(onClick = onDiscard, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.draw_discard_confirm))
            }
        },
        dismissButton = { CancelButton(onDismiss) },
    )
}
