package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RoadChoice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Public places of Paris.
private val START = Point(48.8606, 2.3376)
private val END = Point(48.8656, 2.3212)

@OptIn(ExperimentalCoroutinesApi::class)
class AvoidCostTest {
    @Test
    fun theCostIsWhatTheRouteTakesMoreThanTheFreeOne() {
        assertEquals(AvoidCost(240.0, 1_200.0), costOver(choice(900.0, 6_200.0), choice(660.0, 5_000.0)))
        // Longer to drive and shorter on the ground: only the time is a cost.
        assertEquals(AvoidCost(240.0, 0.0), costOver(choice(900.0, 4_000.0), choice(660.0, 5_000.0)))
        // No time from the service: the distance alone is told.
        assertEquals(AvoidCost(0.0, 1_200.0), costOver(choice(0.0, 6_200.0), choice(660.0, 5_000.0)))
        assertNull(costOver(choice(670.0, 5_050.0), choice(660.0, 5_000.0)))
        assertNull(costOver(choice(900.0, 6_200.0), free = null))
    }

    @Test
    fun itIsAskedOnlyWithSomethingOfTheListAround() =
        runTest {
            var asked = 0
            val plan = RoadPlan(choices = listOf(choice(900.0, 6_200.0)))
            val state = MutableStateFlow(UiState(plan = plan))
            val costs =
                AvoidCosts(state, backgroundScope) {
                    asked++
                    listOf(BlockedWay(choice(660.0, 5_000.0), emptyList()))
                }

            costs.ask(plan)
            runCurrent()
            assertEquals(0, asked)

            state.value = UiState(plan = plan, refused = listOf(RefusedEntry(1u, "Spot", true, RefusedPlace.Spot(START))))
            costs.ask(plan)
            runCurrent()
            assertEquals(1, asked)
            assertEquals(AvoidCost(240.0, 1_200.0), state.value.plan.avoidCost)
        }

    private fun choice(
        timeS: Double,
        lengthM: Double,
    ) = RoadChoice(byteArrayOf(), listOf(START, END), timeS, lengthM, hasToll = false, hasHighway = false, stillAlong = emptyList())
}
