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
