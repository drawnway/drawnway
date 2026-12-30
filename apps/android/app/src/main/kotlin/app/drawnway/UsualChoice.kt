package app.drawnway

import app.drawnway.core.ChoiceFacts
import app.drawnway.core.ChoiceReason
import app.drawnway.core.choiceReasons
import app.drawnway.core.takenKept
import app.drawnway.core.usualChoice

/** What the core compares the routes by. */
internal fun RoadPlan.facts(): List<ChoiceFacts> =
    choices.mapIndexed { index, choice -> factsOf(choice, unlit.getOrNull(index), lanes.getOrNull(index)) }

/** What the core knows of the kinds of route a driver takes. */
internal class Habits(
    /** What each route of a plan is offered for. */
    val reasons: (RoadPlan) -> List<ChoiceReason?> = { choiceReasons(it.facts()) },
    /** The place of the usual kind among those offered. Null while there is no habit. */
    val usual: (List<ChoiceReason?>, List<ChoiceReason>) -> Int? = { offered, taken -> usualChoice(offered, taken)?.toInt() },
    /** How many of the routes taken are kept. */
    val kept: () -> Int = { takenKept().toInt() },
)

/** The choices of the driver with the route of [plan] they take, when they picked it from others. */
internal fun Preferences.taking(
    plan: RoadPlan,
    habits: Habits,
): Preferences {
    // One taken as the app offered it, with no tap on it, tells nothing: counted, a habit would feed itself.
    val chose = plan.choices.size > 1 && plan.byDriver
    val reason = if (usualFirst && chose) habits.reasons(plan).getOrNull(plan.selected) else null
    return if (reason == null) this else copy(takenFor = (takenFor + reason).takeLast(habits.kept()))
}

/** The choices with learning [on] or off. Off, what was learned goes too. */
internal fun Preferences.learningTaken(on: Boolean): Preferences = copy(usualFirst = on, takenFor = if (on) takenFor else emptyList())

/** The state with the kind of route the driver usually takes first and selected, unless they picked one meanwhile. */
internal fun UiState.usualFirst(habits: Habits): UiState {
    // In heavy rain the way that floods least goes before the usual one.
    val open = preferences.usualFirst && plan.choosing && !plan.byDriver && plan.selected == 0 && plan.floods.isEmpty()
    val index = if (open) habits.usual(habits.reasons(plan), preferences.takenFor) else null
    return if (index == null) this else copy(plan = plan.withUsualFirst(index))
}

/** The plan with the route at [index] ahead of the others and marked as the usual one. */
internal fun RoadPlan.withUsualFirst(index: Int): RoadPlan {
    val usual = choices.getOrNull(index) ?: return this
    val order = listOf(index) + (choices.indices - index)
    return copy(
        choices = order.map(choices::get),
        selected = 0,
        unlit = order.map(unlit::getOrNull),
        lanes = order.map(lanes::getOrNull),
        entered = order.map { entered.getOrNull(it).orEmpty() },
        usual = usual,
    )
}
