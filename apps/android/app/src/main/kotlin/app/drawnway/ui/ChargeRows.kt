package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.ChargeActions
import app.drawnway.ElectricCar
import app.drawnway.LineActions
import app.drawnway.LoadedRoute
import app.drawnway.OUTSIDE_C
import app.drawnway.R
import app.drawnway.UnitSystem
import app.drawnway.core.ChargePlan
import app.drawnway.core.ChargeStop
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Plug
import app.drawnway.core.Point
import kotlin.math.roundToInt

private const val USUAL_PERCENT = 80
private const val LEAST_PERCENT = 5f
private const val FULL_PERCENT = 100f
private const val PERCENT_STEPS = 18
private const val SECONDS_A_MINUTE = 60.0
private const val DEGREES_A_TAP = 5
private const val FAHRENHEIT_PER_CELSIUS = 1.8
private const val FAHRENHEIT_AT_ZERO = 32

/** What became of the question of where the chargers are. */
private enum class ChargeAsk { No, Asking, Failed, Known }

/** Whether the battery lasts for the route and, asked for, where to charge. The line of the route is never changed for it. */
@Composable
internal fun ChargeRows(
    route: LoadedRoute,
    car: ElectricCar,
    actions: LineActions,
    onCar: ((ElectricCar) -> ElectricCar) -> Unit,
) {
    val percent by actions.charge.percent.collectAsStateWithLifecycle()
    if (!car.on || route.toPlace != null) return
    if (car.battery(percent) == null) {
        Text(stringResource(R.string.electric_missing), color = MaterialTheme.colorScheme.error)
        return
    }
    var asked by remember(route.line) { mutableStateOf(ChargeAsk.No) }
    val answers by actions.charge.answers.collectAsStateWithLifecycle()
    val heights by actions.charge.heights.last
        .collectAsStateWithLifecycle()
    val answer = answers?.of(route.line)
    LaunchedEffect(route.line, asked == ChargeAsk.Asking) {
        if (asked == ChargeAsk.Asking) asked = if (actions.charge.chargers(route.line) == null) ChargeAsk.Failed else ChargeAsk.No
    }
    val plan = rememberChargePlan(route, car, actions.charge)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        BatteryNow(percent) { actions.charge.percent.value = it }
        ConditionRows(route.line, car, actions.charge, heights?.of(route.line) != null, onCar)
        val chargers = if (answer != null) ChargeAsk.Known else asked
        plan?.let { PlanRows(it, chargers, canNote = route.id != null, actions) { asked = ChargeAsk.Asking } }
    }
}

/** What the battery does for on the route, by all that is known now. Null for another vehicle, and while it is worked out. */
@Composable
internal fun rememberChargePlan(
    route: LoadedRoute,
    car: ElectricCar,
    charge: ChargeActions,
): ChargePlan? {
    val percent by charge.percent.collectAsStateWithLifecycle()
    val answers by charge.answers.collectAsStateWithLifecycle()
    val heights by charge.heights.last
        .collectAsStateWithLifecycle()
    val roads by charge.roads.collectAsStateWithLifecycle()
    val battery = if (car.on && route.toPlace == null) car.battery(percent) else null
    val needs = car.needs()
    val plan by produceState<ChargePlan?>(null, route.line, battery, needs, answers, heights, roads) {
        value = battery?.let { charge.plan(route.line, it, needs, charge.ground(route.line)) }
    }
    return plan
}

/** What else the estimate counts: how cold it is, and the hills of the road. */
@Composable
private fun ConditionRows(
    line: List<Point>,
    car: ElectricCar,
    charge: ChargeActions,
    hills: Boolean,
    onCar: ((ElectricCar) -> ElectricCar) -> Unit,
) {
    val temperature =
        if (LocalUnits.current == UnitSystem.Imperial) {
            stringResource(R.string.ev_fahrenheit, fahrenheit(car.outsideC))
        } else {
            stringResource(R.string.ev_celsius, car.outsideC)
        }
    val step = { by: Int -> onCar { it.copy(outsideC = (it.outsideC + by).coerceIn(OUTSIDE_C)) } }
    Text(stringResource(R.string.ev_outside, temperature))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ step(-DEGREES_A_TAP) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ev_colder)) }
        OutlinedButton({ step(DEGREES_A_TAP) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ev_warmer)) }
    }
    var asking by remember(line) { mutableStateOf(false) }
    var failed by remember(line) { mutableStateOf(false) }
    LaunchedEffect(line, asking) {
        if (asking) {
            failed = charge.heights.ask(line) == null
            asking = false
        }
    }
    Text(
        stringResource(if (hills) R.string.ev_hills_counted else R.string.ev_flat),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (failed && !hills) Text(stringResource(R.string.plan_climbs_none), color = MaterialTheme.colorScheme.error)
    if (!hills) {
        OutlinedButton({ asking = true }, Modifier.heightIn(min = 48.dp), enabled = !asking) {
            Text(stringResource(R.string.ev_count_hills))
        }
    }
}

private fun fahrenheit(celsius: Int): Int = (celsius * FAHRENHEIT_PER_CELSIUS + FAHRENHEIT_AT_ZERO).roundToInt()

@Composable
internal fun BatteryNow(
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
    asked: ChargeAsk,
    canNote: Boolean,
    actions: LineActions,
    onAsk: () -> Unit,
) {
    val left = plan.arrivePercent
    val news =
        when {
            asked == ChargeAsk.Asking -> stringResource(R.string.electric_asking)
            asked == ChargeAsk.Failed -> stringResource(R.string.nearby_failed)
            left != null -> stringResource(R.string.electric_arrives, left.toInt())
            asked == ChargeAsk.Known -> stringResource(R.string.electric_gap, rememberDistanceText(plan.reachM))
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
    if (left == null && (asked == ChargeAsk.No || asked == ChargeAsk.Failed)) {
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
            TextButton({ actions.addNote(stop.onRoute, note, null) }, Modifier.heightIn(min = 48.dp)) {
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
    val plugs =
        if (charger.mapped) {
            charger.plugs.map { stringResource(it.plug.label()) }
        } else {
            listOf(stringResource(R.string.ev_plug_unknown))
        }
    return (listOf(power) + plugs + listOfNotNull(charger.operator)).joinToString(" · ")
}

/** The name a plug goes by everywhere. */
@StringRes
internal fun Plug.label(): Int =
    when (this) {
        Plug.TYPE1 -> R.string.ev_plug_type1
        Plug.TYPE2 -> R.string.ev_plug_type2
        Plug.CCS1 -> R.string.ev_plug_ccs1
        Plug.CCS2 -> R.string.ev_plug_ccs2
        Plug.CHADEMO -> R.string.ev_plug_chademo
        Plug.NACS -> R.string.ev_plug_nacs
        Plug.GB_AC -> R.string.ev_plug_gb_ac
        Plug.GB_DC -> R.string.ev_plug_gb_dc
    }
