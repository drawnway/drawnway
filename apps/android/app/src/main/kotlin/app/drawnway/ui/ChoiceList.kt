package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RiddenVehicle
import app.drawnway.RoadActions
import app.drawnway.RoadPlan
import app.drawnway.RouteChoice
import app.drawnway.WayCost
import app.drawnway.cheapest
import app.drawnway.core.ChoiceReason
import app.drawnway.core.RoadChoice
import app.drawnway.core.TollSum
import app.drawnway.core.choiceReasons
import app.drawnway.costs
import app.drawnway.facts
import app.drawnway.moneyText
import app.drawnway.roadNames

/** What a route keeps off, each a tap that asks for the way again, and the stops. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeepOffChips(
    preferences: Preferences,
    busy: Boolean,
    takesStop: Boolean,
    actions: RoadActions,
) {
    // One row to scroll: wrapped, the chips pushed the routes off a small screen.
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        // As in the menu: the route service has no say on tolls for these two.
        if (preferences.routeChoice != RouteChoice.Shortest && preferences.ridden != RiddenVehicle.Scooter) {
            KeepOffChip(R.string.chip_no_toll, preferences.avoidTolls, busy) { on -> actions.prefer { it.copy(avoidTolls = on) } }
            KeepOffChip(R.string.chip_no_highway, preferences.avoidHighways, busy) { on -> actions.prefer { it.copy(avoidHighways = on) } }
        }
        if (preferences.routeChoice == RouteChoice.Comfortable) {
            KeepOffChip(R.string.chip_lights, preferences.lightCrossings, busy) { on -> actions.prefer { it.copy(lightCrossings = on) } }
        }
        KeepOffChip(R.string.chip_no_ferry, preferences.avoidFerries, busy) { on -> actions.prefer { it.copy(avoidFerries = on) } }
        KeepOffChip(R.string.chip_no_unpaved, preferences.avoidUnpaved, busy) { on -> actions.prefer { it.copy(avoidUnpaved = on) } }
        if (takesStop) {
            AssistChip(
                onClick = actions.findStop,
                enabled = !busy,
                label = { Text(stringResource(R.string.stop_add)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun KeepOffChip(
    @StringRes label: Int,
    on: Boolean,
    busy: Boolean,
    onChange: (Boolean) -> Unit,
) {
    FilterChip(
        selected = on,
        enabled = !busy,
        onClick = { onChange(!on) },
        label = { Text(stringResource(label)) },
        leadingIcon = if (on) ({ Icon(painterResource(R.drawable.ic_check), contentDescription = null) }) else null,
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

/** The routes offered: how long each takes, why to take it and by which road it goes. */
@Composable
internal fun ChoiceList(
    plan: RoadPlan,
    countUnlit: Boolean,
    aKilometer: TollSum?,
    onSelect: (Int) -> Unit,
) {
    val reasons = remember(plan.choices, plan.unlit, plan.lanes) { choiceReasons(plan.facts()) }
    val names = remember(plan.choices) { plan.roadNames() }
    val costs = remember(plan.choices, aKilometer) { plan.choices.costs(aKilometer) }
    val cheapest = costs.cheapest()
    Column(Modifier.selectableGroup().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        plan.choices.forEachIndexed { index, choice ->
            val unlit = plan.unlit.getOrNull(index).takeIf { countUnlit }
            val why =
                whyOf(
                    reasons.getOrNull(index),
                    drier = choice === plan.drier,
                    lit = choice === plan.wellLit,
                    cheapest = index == cheapest,
                    usual = choice === plan.usual,
                )
            val via = names.getOrNull(index)
            val told = toldBy(why, via, stringResource(R.string.reason_other), alone = plan.choices.size == 1)
            ChoiceRow(choice, told, unlit, costs.getOrNull(index), selected = plan.lookedAt == null && index == plan.selected) {
                onSelect(index)
            }
        }
    }
}

@StringRes
private fun ChoiceReason.text(): Int =
    when (this) {
        ChoiceReason.NO_FERRY -> R.string.reason_no_ferry
        ChoiceReason.NO_TOLL -> R.string.reason_no_toll
        ChoiceReason.WIDEST -> R.string.reason_widest
        ChoiceReason.STRAIGHTEST -> R.string.reason_straightest
        ChoiceReason.FASTEST -> R.string.reason_fastest
        ChoiceReason.SHORTEST -> R.string.reason_shortest
        ChoiceReason.FEWEST_UNLIT -> R.string.reason_fewest_unlit
        ChoiceReason.FEWEST_TURNS -> R.string.reason_fewest_turns
        ChoiceReason.NO_HIGHWAY -> R.string.reason_no_highway
        ChoiceReason.CURVIEST -> R.string.reason_curviest
    }

/** The reason to take a route and what else speaks for it. Empty with nothing. */
@Composable
private fun whyOf(
    reason: ChoiceReason?,
    drier: Boolean,
    lit: Boolean,
    cheapest: Boolean,
    usual: Boolean,
): String =
    listOfNotNull(
        if (drier) stringResource(R.string.reason_drier) else null,
        reason?.let { stringResource(it.text()) },
        if (lit) stringResource(R.string.reason_better_lit) else null,
        if (cheapest) stringResource(R.string.reason_cheapest) else null,
        if (usual) stringResource(R.string.reason_usual) else null,
    ).joinToString(" · ")

/** What a route of the list is called, and the road told under it. */
internal data class ToldBy(
    val title: String,
    val via: String?,
)

/**
 * The reason to take a route is its title. With none, the road it goes by is, or several of them
 * would all be called [other]. The only one there is needs no title.
 */
internal fun toldBy(
    why: String,
    via: String?,
    other: String,
    alone: Boolean,
): ToldBy =
    when {
        why.isNotEmpty() || alone -> ToldBy(why, via)
        via != null -> ToldBy(via, null)
        else -> ToldBy(other, null)
    }

@Composable
private fun ChoiceRow(
    choice: RoadChoice,
    told: ToldBy,
    unlit: Int?,
    cost: WayCost?,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val distance = rememberDistanceText(choice.lengthM)
    val duration = rememberDurationText(choice.timeS)
    // A time the service did not give is left out, not shown as none.
    val main = if (choice.timeS > 0.0) duration else distance
    val rest = listOfNotNull(distance.takeIf { choice.timeS > 0.0 }, cost?.text(), told.via).joinToString(" · ")
    val uses = usesOf(choice, unlit)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) routeTint() else colors.surface,
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        BoxWithConstraints {
            // With no width for two columns, the time goes over what is told of the way.
            val stacked = stacks(maxWidth.value, LocalDensity.current.fontScale)
            val time = @Composable { modifier: Modifier ->
                Text(
                    main,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) routeColor() else colors.onSurface,
                    modifier = modifier,
                )
            }
            val inside = Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 10.dp)
            Row(inside, verticalAlignment = Alignment.CenterVertically) {
                if (!stacked) time(Modifier.weight(MAIN_SHARE).padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    if (stacked) time(Modifier)
                    if (told.title.isNotEmpty()) Text(told.title, style = MaterialTheme.typography.titleMedium)
                    if (rest.isNotEmpty()) Text(rest, style = MaterialTheme.typography.bodyMedium)
                    if (uses.isNotEmpty()) Text(uses, style = MaterialTheme.typography.bodySmall)
                }
                // Its room is kept when not selected, so the columns of the rows line up.
                Box(Modifier.padding(start = 8.dp).size(24.dp)) {
                    if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = routeColor())
                }
            }
        }
    }
}

/** The cost of a way, saying when a toll comes on top of it. */
@Composable
private fun WayCost.text(): String {
    val sum = moneyText(running.toDouble(), currency, LocalResources.current.configuration.locales[0])
    return if (hasToll) stringResource(R.string.cost_and_toll, sum) else sum
}

/** What the driver would want to know of a route before taking it. Unknown is said by saying nothing. */
@Composable
private fun usesOf(
    choice: RoadChoice,
    unlit: Int?,
): String {
    val along =
        choice.stillAlong
            .map { it.street }
            .distinct()
            .map { stringResource(R.string.road_along, it) }
    val roads =
        listOfNotNull(
            unlit?.let { pluralStringResource(R.plurals.road_unlit, it, it) },
            stringResource(R.string.road_toll).takeIf { choice.hasToll },
            stringResource(R.string.road_ferry).takeIf { choice.hasFerry },
            stringResource(R.string.road_highway).takeIf { choice.hasHighway },
        )
    return (along + roads).joinToString(" · ")
}

/** The room of the time beside the rest of a row, as a share of it. */
private const val MAIN_SHARE = 0.55f
