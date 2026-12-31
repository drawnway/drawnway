package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.ChargeActions
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.aKilometer
import app.drawnway.core.TollSum
import app.drawnway.core.TripCost
import app.drawnway.core.tripCost
import app.drawnway.moneyText
import app.drawnway.planNow
import app.drawnway.tollsNow

/** What the sum of a trip has in it. */
internal enum class CostOf(
    @StringRes val label: Int,
) {
    Running(R.string.cost_running),
    Tolls(R.string.cost_tolls),
    Both(R.string.cost_both),
}

/** Null with no sum to tell. */
internal fun costOf(
    running: Boolean,
    pricedTolls: Boolean,
): CostOf? =
    when {
        running && pricedTolls -> CostOf.Both
        running -> CostOf.Running
        pricedTolls -> CostOf.Tolls
        else -> null
    }

/** What the driver wants to know of a route first, in a line each: the money, the battery and the crossings. */
@Composable
internal fun RouteAnswer(
    route: LoadedRoute,
    state: UiState,
    charge: ChargeActions,
) {
    if (route.toPlace != null) return
    val lines = costLines(route, state) + listOfNotNull(chargeLine(route, state, charge), unlitLine(state))
    if (lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (line in lines) Text(line, style = MaterialTheme.typography.titleMedium)
    }
}

/** The whole cost of the route in one money, or null while a part of it is not known. */
@Composable
internal fun wholeCost(
    route: LoadedRoute,
    state: UiState,
): TollSum? {
    val each = state.preferences.aKilometer
    val tolls = state.tollsNow
    val cost = remember(route.lengthMeters, each, tolls) { tripCost(route.lengthMeters, each, tolls) }
    return cost.sums.singleOrNull()?.takeIf { it.amount > 0.0 && tolls != null && cost.unpriced == 0u }
}

@Composable
private fun costLines(
    route: LoadedRoute,
    state: UiState,
): List<String> {
    val each = state.preferences.aKilometer
    val tolls = state.tollsNow
    val locale = LocalResources.current.configuration.locales[0]
    val cost: TripCost = remember(route.lengthMeters, each, tolls) { tripCost(route.lengthMeters, each, tolls) }
    val sum = cost.sums.joinToString(" + ") { moneyText(it.amount, it.currency, locale) }
    val unpriced = cost.unpriced.toInt()
    return listOfNotNull(
        costOf(each != null, tolls != null && tolls.priced > 0u)?.let { stringResource(it.label, sum) },
        if (unpriced > 0) pluralStringResource(R.plurals.cost_unpriced, unpriced, unpriced) else null,
        if (each != null && tolls == null) stringResource(R.string.cost_tolls_unknown) else null,
    )
}

@Composable
private fun chargeLine(
    route: LoadedRoute,
    state: UiState,
    charge: ChargeActions,
): String? {
    val car = state.preferences.electricCar
    val plan = rememberChargePlan(route, car, charge)
    return when {
        !car.on -> {
            null
        }

        car.battery(1) == null -> {
            stringResource(R.string.electric_missing)
        }

        plan == null -> {
            null
        }

        else -> {
            plan.arrivePercent?.let { stringResource(R.string.electric_arrives, it.toInt()) }
                ?: stringResource(R.string.electric_short, rememberDistanceText(plan.reachM))
        }
    }
}

/** How many crossings and turns have no light. None is news of its own: no language has a good plural of zero. */
@Composable
internal fun unlitText(count: Int): String =
    if (count == 0) stringResource(R.string.road_all_lit) else pluralStringResource(R.plurals.road_unlit, count, count)

/** Known for a route just chosen among those calculated. Of any other nothing is said. */
@Composable
private fun unlitLine(state: UiState): String? {
    val plan = state.planNow() ?: return null
    val unlit = plan.unlit.getOrNull(plan.selected) ?: return null
    return unlitText(unlit)
}

/** The rest of what is known of the route, one tap away so that the start is seen with no scroll. */
@Composable
internal fun RouteDetails(
    route: LoadedRoute,
    content: @Composable () -> Unit,
) {
    var open by rememberSaveable(route.id, route.name) { mutableStateOf(false) }
    if (open) content()
    TextButton({ open = !open }, Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(if (open) R.string.route_details_less else R.string.route_details))
    }
}
