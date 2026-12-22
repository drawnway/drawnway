package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WelcomeTest {
    @Test
    fun aNewDriverAgreesToTheTermsBeforeAnythingElse() {
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 0, tourSeen = false, currentTerms = 1))
        // Having seen the tour on an older install does not stand in for agreeing.
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 0, tourSeen = true, currentTerms = 1))
    }

    @Test
    fun theTourComesOnceAfterTheTerms() {
        assertEquals(WelcomeStep.Tour, welcomeStep(acceptedTerms = 1, tourSeen = false, currentTerms = 1))
        assertNull(welcomeStep(acceptedTerms = 1, tourSeen = true, currentTerms = 1))
    }

    @Test
    fun changedTermsAreAskedAgainAndTheTourIsNot() {
        assertEquals(WelcomeStep.Terms, welcomeStep(acceptedTerms = 1, tourSeen = true, currentTerms = 2))
        assertNull(welcomeStep(acceptedTerms = 2, tourSeen = true, currentTerms = 2))
    }
}
