package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.ChargeView
import app.drawnway.ElectricActions
import app.drawnway.R
import app.drawnway.core.LiveCharge
import app.drawnway.core.NearbyPlace
import kotlin.math.roundToInt

private const val STEP_PERCENT = 5
private const val QUICK_CHARGE_PERCENT = 80
private const val FULL = 100f

/** The battery while driving: what is left, what will be on arrival and the way to a charger. */
@Composable
internal fun ChargeDriving(
    actions: ElectricActions,
    /** The driver has left the line of the route. */
    offRoute: Boolean,
) {
    val view by actions.view.collectAsStateWithLifecycle()
    val live = view.live ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        ChargeNow(live, actions)
        val target = view.target
        if (target !=
            null
        ) {
            Headed(target, chargerStage(view.atCharger, target.distanceM - live.alongM, offRoute), actions)
        } else {
            Offer(view, actions)
        }
    }
}

@Composable
private fun ChargeNow(
    live: LiveCharge,
    actions: ElectricActions,
) {
    Text(stringResource(R.string.ev_now, live.nowPercent.roundToInt()), style = MaterialTheme.typography.titleMedium)
    val arrive = live.arrivePercent
    val news =
        when {
            arrive == null -> stringResource(R.string.ev_not_reached)
            live.short -> stringResource(R.string.ev_below_reserve, arrive.toInt())
            else -> stringResource(R.string.electric_arrives, arrive.toInt())
        }
    Text(
        news,
        color = if (live.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WideButton(stringResource(R.string.ev_less, STEP_PERCENT), Modifier.weight(1f)) { actions.nudge(-STEP_PERCENT) }
        WideButton(stringResource(R.string.ev_more, STEP_PERCENT), Modifier.weight(1f)) { actions.nudge(STEP_PERCENT) }
    }
}

@Composable
private fun Offer(
    view: ChargeView,
    actions: ElectricActions,
) {
    when {
        view.asking -> Text(stringResource(R.string.electric_asking))
        view.failed -> Text(stringResource(R.string.nearby_failed))
        view.none -> Text(stringResource(R.string.ev_none), color = MaterialTheme.colorScheme.error)
    }
    if (view.holding) {
        WideButton(stringResource(R.string.ev_back), Modifier.fillMaxWidth(), actions.back)
    } else {
        WideButton(stringResource(R.string.ev_go), Modifier.fillMaxWidth(), actions.go)
    }
}

/** How far a driver headed for a charger has got. */
internal sealed interface ChargerStage {
    data object At : ChargerStage

    /** Still on the route, to be left in [inM]. */
    data class Leaves(
        val inM: Double,
    ) : ChargerStage

    data object Going : ChargerStage
}

/** With the charger beside a place of the route still [aheadM] ahead. A driver who left the route is not told to leave it. */
internal fun chargerStage(
    atCharger: Boolean,
    aheadM: Double,
    offRoute: Boolean,
): ChargerStage =
    when {
        atCharger -> ChargerStage.At
        offRoute || aheadM <= 0 -> ChargerStage.Going
        else -> ChargerStage.Leaves(aheadM)
    }

/** On the way to a charger, or at it. */
@Composable
private fun Headed(
    target: NearbyPlace,
    stage: ChargerStage,
    actions: ElectricActions,
) {
    val name = nearbyName(target)
    val where =
        when (stage) {
            ChargerStage.At -> stringResource(R.string.ev_at, name)
            is ChargerStage.Leaves -> stringResource(R.string.ev_leave, name, rememberDistanceText(stage.inM))
            ChargerStage.Going -> stringResource(R.string.ev_going, name)
        }
    Text(where, style = MaterialTheme.typography.titleMedium)
    chargerText(target)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (stage == ChargerStage.At) {
        Button({ actions.set(QUICK_CHARGE_PERCENT) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(stringResource(R.string.ev_charged, QUICK_CHARGE_PERCENT))
        }
    }
    WideButton(stringResource(R.string.ev_taken), Modifier.fillMaxWidth(), actions.taken)
    WideButton(stringResource(R.string.ev_back), Modifier.fillMaxWidth(), actions.back)
}

@Composable
private fun WideButton(
    text: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick, modifier.heightIn(min = 56.dp)) { Text(text) }
}

/** At the end of a drive: the driver says what the car shows, and the next estimate is closer. */
@Composable
internal fun ChargeArrived(actions: ElectricActions) {
    val view by actions.view.collectAsStateWithLifecycle()
    val estimate = view.arrivedPercent ?: return
    var left by rememberSaveable(estimate) { mutableIntStateOf(estimate) }
    val question = stringResource(R.string.ev_left_question, left)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text(question, style = MaterialTheme.typography.titleMedium)
        Slider(
            value = left.toFloat(),
            onValueChange = { left = it.roundToInt() },
            valueRange = 0f..FULL,
            modifier = Modifier.semantics { contentDescription = question },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ actions.learnt(left) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ev_keep)) }
            TextButton({ actions.learnt(null) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ev_skip)) }
        }
    }
}
