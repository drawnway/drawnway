package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeTest {
    @Test
    fun aNewDriverAgreesToTheTermsBeforeAnythingElse() {
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 0, lookupsAsked = true, tourSeen = false, currentTerms = 1))
        // Having seen the tour on an older install does not stand in for agreeing.
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 0, lookupsAsked = true, tourSeen = true, currentTerms = 1))
    }

    @Test
    fun theTourComesOnceAfterTheTerms() {
        assertEquals(WelcomeStep.Tour, welcomeStep(acceptedTerms = 1, lookupsAsked = true, tourSeen = false, currentTerms = 1))
        assertNull(welcomeStep(acceptedTerms = 1, lookupsAsked = true, tourSeen = true, currentTerms = 1))
    }

    @Test
    fun changedTermsAreAskedAgainAndTheTourIsNot() {
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 1, lookupsAsked = true, tourSeen = true, currentTerms = 2))
        assertNull(welcomeStep(acceptedTerms = 2, lookupsAsked = true, tourSeen = true, currentTerms = 2))
    }

    @Test
    fun onlineLookupsAreAskedOnceAfterTheTermsAndBeforeTheApp() {
        val step = welcomeStep(acceptedTerms = 2, lookupsAsked = false, tourSeen = true, currentTerms = 2)
        assertEquals(WelcomeStep.Lookups, step)
        assertTrue(step.blocksTheApp())
        assertTrue(WelcomeStep.Terms.blocksTheApp())
        assertFalse(WelcomeStep.Tour.blocksTheApp())
    }

    @Test
    fun theTermsInForceAreNewerThanTheFirstOnes() {
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 1, lookupsAsked = true, tourSeen = true))
    }
}
