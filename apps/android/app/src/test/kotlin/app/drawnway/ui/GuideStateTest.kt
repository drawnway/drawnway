package app.drawnway.ui

import app.drawnway.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuideStateTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun nextAndBackMoveOneStepAndStayInsideTheTour() {
        assertEquals(1, nextStep(page = 0, count = 6))
        assertEquals(5, nextStep(page = 5, count = 6))
        assertEquals(4, previousStep(page = 5))
        assertEquals(0, previousStep(page = 0))
    }

    @Test
    fun theFirstTimeTheTourIsLeftOnlyAtItsLastStep() {
        assertEquals(listOf(false, false, true), (0..2).map { mayLeaveTour(it, count = 3, required = true) })
        assertTrue(mayLeaveTour(page = 0, count = 3, required = false))
        assertEquals(GuidePage.Why, TOUR.first())
    }

    @Test
    fun theDifferencesPlayToTheLastOneAndStopWhereTheDriverPicksOne() {
        val played = generateSequence(Difference.Way) { it.next(picked = false) }.toList()
        assertEquals(Difference.entries, played)
        assertNull(Difference.Way.next(picked = true))
    }

    @Test
    fun theMoreWaysComeUpOneAfterAnotherAndAreAllThereAtTheEnd() {
        val ways = 0 until 5
        assertTrue(ways.all { wayShown(0f, it) == 0f && wayShown(1f, it) == 1f })
        assertTrue(ways.zipWithNext().all { (first, next) -> wayShown(0.4f, first) >= wayShown(0.4f, next) })
        assertTrue(wayShown(0.15f, 0) > 0f)
        assertEquals(0f, wayShown(0.15f, 1), 0f)
    }

    @Test
    fun quickTapsSkipNoStepOfTheFirstTour() {
        assertEquals(1, stepAhead(settled = 0, target = 1, count = 5, required = true))
        assertEquals(2, stepAhead(settled = 0, target = 1, count = 5, required = false))
        assertEquals(4, stepAhead(settled = 4, target = 4, count = 5, required = true))
    }

    @Test
    fun theLowBatteryOfThePictureIsFilledAtTheChargerAndNeverRunsOut() {
        val moments = (0..100).map { electricMoment(it / 100f, low = true) }
        assertTrue(moments.all { it.battery in 0.1f..1f && it.travelled in 0f..1f })
        assertTrue(moments.zipWithNext().all { (before, after) -> after.travelled >= before.travelled })
        assertTrue(electricMoment(0.6f, low = true).battery > electricMoment(0.4f, low = true).battery)
        assertEquals(1f, electricMoment(1f, low = true).travelled, 0.001f)
        assertEquals(0.4f, electricMoment(1f, low = false).battery, 0.001f)
    }

    @Test
    fun theTourNeverCoversATripAndTheTermsAreNotHidden() {
        assertNull(WelcomeStep.Tour.during(Phase.Driving))
        assertEquals(WelcomeStep.Tour, WelcomeStep.Tour.during(Phase.Idle))
        assertEquals(WelcomeStep.Terms, WelcomeStep.Terms.during(Phase.Driving))
    }

    @Test
    fun aFreshInstallHasNotBeenUsed() {
        assertFalse(usedBefore(files.root))
        files.newFolder("routes")
        assertFalse(usedBefore(files.root))
    }

    @Test
    fun savedRoutesOrTripsMeanTheAppWasUsed() {
        files.newFolder("routes")
        files.newFile("routes/index")
        assertTrue(usedBefore(files.root))
    }

    @Test
    fun aTripHistoryAloneMeansTheAppWasUsed() {
        files.newFile("trips.tsv")
        assertTrue(usedBefore(files.root))
    }
}
