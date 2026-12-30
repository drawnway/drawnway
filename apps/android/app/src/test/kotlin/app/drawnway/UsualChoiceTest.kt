package app.drawnway

import app.drawnway.core.ChoiceReason
import app.drawnway.core.FloodPlace
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UsualChoiceTest {
    private val fast = choice(600.0)
    private val wide = choice(700.0)
    private val plan = RoadPlan(choices = listOf(fast, wide), unlit = listOf(3, 1), lanes = listOf(1.5, null), choosing = true)
    private val habits =
        Habits(
            reasons = { listOf(ChoiceReason.FASTEST, ChoiceReason.WIDEST) },
            usual = { offered, taken -> taken.lastOrNull()?.let(offered::indexOf)?.takeIf { it >= 0 } },
            kept = { 3 },
        )

    @Test
    fun theUsualKindGoesFirstWithAllThatIsKnownOfIt() {
        val now = UiState(plan = plan, preferences = Preferences(takenFor = listOf(ChoiceReason.WIDEST))).usualFirst(habits).plan

        assertEquals(listOf(wide, fast), now.choices)
        assertSame(wide, now.chosen)
        assertSame(wide, now.usual)
        assertEquals(listOf(1, 3), now.unlit)
        assertEquals(listOf(null, 1.5), now.lanes)
    }

    @Test
    fun aRouteTheDriverPickedStaysAndSoDoesTheOrderWithTheSwitchOff() {
        val used = Preferences(takenFor = listOf(ChoiceReason.WIDEST))
        val picked = UiState(plan = plan.picking(0), preferences = used)
        assertSame(picked, picked.usualFirst(habits))
        val off = UiState(plan = plan, preferences = used.copy(usualFirst = false))
        assertSame(off, off.usualFirst(habits))
        assertNull(UiState(plan = plan).usualFirst(habits).plan.usual)
        // Where places flood now, the driest goes before the usual one.
        val floods = listOf(FloodPlace(emptyList(), false, 0u, emptyList()))
        val wet = UiState(plan = plan.copy(floods = floods), preferences = used)
        assertSame(wet, wet.usualFirst(habits))
    }

    @Test
    fun onlyARouteTakenOverAnotherIsLearnedFromAndTheOldestGoes() {
        val fastest = Preferences(takenFor = List(3) { ChoiceReason.FASTEST })
        val after = fastest.taking(plan.picking(1), habits)
        assertEquals(listOf(ChoiceReason.FASTEST, ChoiceReason.FASTEST, ChoiceReason.WIDEST), after.takenFor)

        assertTrue(Preferences().taking(plan.copy(choices = listOf(fast)).picking(0), habits).takenFor.isEmpty())
        assertTrue(Preferences(usualFirst = false).taking(plan.picking(0), habits).takenFor.isEmpty())
    }

    @Test
    fun oneTakenAsOfferedDoesNotFeedTheHabit() {
        val offered = plan.withUsualFirst(1)
        assertTrue(Preferences().taking(plan, habits).takenFor.isEmpty())
        assertTrue(Preferences().taking(offered, habits).takenFor.isEmpty())
        assertEquals(1, Preferences().taking(offered.picking(0), habits).takenFor.size)
    }

    @Test
    fun switchedOffItForgetsWhatItLearned() {
        val used = Preferences(takenFor = listOf(ChoiceReason.WIDEST))
        assertTrue(
            used
                .learningTaken(false)
                .learningTaken(true)
                .takenFor
                .isEmpty(),
        )
        assertEquals(used, used.learningTaken(true))
    }

    @Test
    fun whatWasLearnedIsKeptWithTheChoices() {
        val used = Preferences(usualFirst = false, takenFor = listOf(ChoiceReason.WIDEST, ChoiceReason.NO_TOLL))
        val read = Preferences().withAssist(used.assistValues(), Preferences())
        assertEquals(used.takenFor, read.takenFor)
        assertEquals(false, read.usualFirst)
        val unknown = Preferences().withAssist(mapOf("taken_for" to "WIDEST,NEWER"), Preferences())
        assertEquals(listOf(ChoiceReason.WIDEST), unknown.takenFor)
    }

    private fun choice(timeS: Double) =
        RoadChoice(
            byteArrayOf(),
            listOf(Point(0.0, 0.0), Point(0.0, 0.1)),
            timeS,
            5_000.0,
            hasToll = false,
            hasHighway = false,
            stillAlong = emptyList(),
        )
}
