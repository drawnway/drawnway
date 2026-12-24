package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.ElectricCar
import app.drawnway.LineActions
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.core.ChargePlan
import app.drawnway.core.ChargeStop
import app.drawnway.core.NearbyPlace
import kotlin.math.roundToInt

private const val USUAL_PERCENT = 80
private const val LEAST_PERCENT = 5f
private const val FULL_PERCENT = 100f
private const val PERCENT_STEPS = 18
private const val SECONDS_A_MINUTE = 60.0

/** What became of the question of where the chargers are. */
private sealed interface Chargers {
    data object NotAsked : Chargers

    data object Asking : Chargers

    data object Failed : Chargers

    class Known(
        val answer: ByteArray,
    ) : Chargers
}

/** Whether the battery lasts for the route and, asked for, where to charge. The line of the route is never changed for it. */
@Composable
internal fun ChargeRows(
    route: LoadedRoute,
    car: ElectricCar,
    actions: LineActions,
) {
    var percent by rememberSaveable { mutableIntStateOf(USUAL_PERCENT) }
    if (!car.on || route.toPlace != null) return
    val battery = car.battery(percent)
    if (battery == null) {
        Text(stringResource(R.string.electric_missing), color = MaterialTheme.colorScheme.error)
        return
    }
    var chargers by remember(route.line) { mutableStateOf<Chargers>(Chargers.NotAsked) }
    LaunchedEffect(route.line, chargers == Chargers.Asking) {
        if (chargers == Chargers.Asking) {
            chargers = actions.charge.chargers(route.line)?.let(Chargers::Known) ?: Chargers.Failed
        }
    }
    val plan by produceState<ChargePlan?>(null, route.line, battery, chargers) {
        value = actions.charge.plan(route.line, battery, (chargers as? Chargers.Known)?.answer)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        BatteryNow(percent) { percent = it }
        plan?.let { PlanRows(it, chargers, canNote = route.id != null, actions) { chargers = Chargers.Asking } }
    }
}

@Composable
private fun BatteryNow(
    percent: Int,
    onChange: (Int) -> Unit,
) {
    val label = stringResource(R.string.electric_now, percent)
    Text(label, style = MaterialTheme.typography.titleSmall)
    Slider(
        value = percent.toFloat(),
        onValueChange = { onChange(it.roundToInt()) },
        valueRange = LEAST_PERCENT..FULL_PERCENT,
        steps = PERCENT_STEPS,
        modifier = Modifier.semantics { contentDescription = label },
    )
}

@Composable
private fun PlanRows(
    plan: ChargePlan,
    chargers: Chargers,
    canNote: Boolean,
    actions: LineActions,
    onAsk: () -> Unit,
) {
    val left = plan.arrivePercent
    val news =
        when {
            chargers == Chargers.Asking -> stringResource(R.string.electric_asking)
            chargers == Chargers.Failed -> stringResource(R.string.nearby_failed)
            left != null -> stringResource(R.string.electric_arrives, left.toInt())
            chargers is Chargers.Known -> stringResource(R.string.electric_gap, rememberDistanceText(plan.reachM))
            else -> stringResource(R.string.electric_short, rememberDistanceText(plan.reachM))
        }
    Text(news, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    for (stop in plan.stops) StopRow(stop, canNote, actions)
    if (plan.stops.isNotEmpty()) {
        Text(
            stringResource(R.string.electric_source),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (left == null && (chargers == Chargers.NotAsked || chargers == Chargers.Failed)) {
        OutlinedButton(onAsk, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.electric_find)) }
    }
}

@Composable
private fun StopRow(
    stop: ChargeStop,
    canNote: Boolean,
    actions: LineActions,
) {
    val name = nearbyName(stop.place)
    val time = rememberElapsedText(stop.minutes * SECONDS_A_MINUTE)
    val charge = stringResource(R.string.electric_stop, stop.arrivePercent.toInt(), stop.leavePercent.roundToInt(), time)
    Column(Modifier.fillMaxWidth()) {
        Text("$name · ${rememberDistanceText(stop.place.distanceM)}", style = MaterialTheme.typography.titleMedium)
        Text(charge)
        chargerText(stop.place)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (canNote) {
            val note = stringResource(R.string.electric_note_text, name)
            TextButton({ actions.addNote(stop.onRoute, note) }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.electric_remind))
            }
        }
    }
}

/** The power of a charger and who runs it, where the map has them. */
@Composable
internal fun chargerText(place: NearbyPlace): String? {
    val charger = place.charger ?: return null
    val power = charger.kw?.let { stringResource(R.string.electric_kw, it.roundToInt()) } ?: stringResource(R.string.electric_kw_unknown)
    return listOfNotNull(power, charger.operator).joinToString(" · ")
}
