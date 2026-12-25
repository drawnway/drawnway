package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteProblem
import app.drawnway.core.WarnedStretch
import org.junit.Assert.assertEquals
import org.junit.Test

private val RULES = listOf("dwrules1,900,-,0,0", "b,400,440,Main Street").joinToString("\n") { it.replace(',', '\t') }

class RouteRulesTest {
    private val line = listOf(Point(0.0, 0.0), Point(0.0, 0.1))
    private val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = line, id = "a", load = 1uL)
    private val low = RouteProblem(ProblemKind.LOW_BRIDGE, 100.0, 120.0, Point(0.0, 0.01), null, line)
    private val turn = RouteProblem(ProblemKind.BANNED_TURN, 400.0, 440.0, Point(0.0, 0.04), null, line)

    private fun state(preferences: Preferences) =
        UiState(
            route = route,
            phase = Phase.Ready,
            preferences = preferences,
            routeCheck = RouteCheckState(route = route, check = RouteCheck(listOf(low, turn), 900.0, 900.0, true)),
        )

    @Test
    fun aVehicleThatMayNotFitIsAskedAboutWithTheQuestionsOff() {
        assertEquals(listOf(low, turn), state(Preferences(askToRecalculate = false)).question())
    }

    @Test
    fun aBannedTurnIsForbiddenAndALowBridgeIsNot() {
        assertEquals(setOf(turn), listOf(low, turn).toBeRecalculated())
    }

    @Test
    fun whatTheMapToldIsReadBackBesideTheAnswers() {
        val kept = KeptAsDrawn.adding(null, 7, listOf(low)).copy(rules = listOf(RULES, "").joinToString("\n"))

        val back = checkNotNull(KeptAsDrawn.decode(kept.encode()))

        assertEquals(kept.problems, back.problems)
        assertEquals(RULES, back.rules)
    }

    @Test
    fun theStretchesOfTheRouteAreSaidUnlessTheSwitchIsOff() {
        val said = listOf(WarnedStretch(100.0, 120.0, ProblemKind.LOW_BRIDGE), WarnedStretch(400.0, 440.0, ProblemKind.BANNED_TURN))

        assertEquals(1uL to said, state(Preferences()).warned())
        assertEquals(1uL to emptyList<WarnedStretch>(), state(Preferences(keptWarnings = false)).warned())
    }
}
