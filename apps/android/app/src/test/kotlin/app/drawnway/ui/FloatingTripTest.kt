package app.drawnway.ui

import app.drawnway.Phase
import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingTripTest {
    @Test
    fun theSmallWindowShowsWhatTheTripIsDoing() {
        assertEquals(Floating.Trip, floatingOf(Phase.Driving, paused = false))
        assertEquals(Floating.Paused, floatingOf(Phase.Driving, paused = true))
        assertEquals(Floating.Arrived, floatingOf(Phase.Arrived, paused = false))
        // A trip stopped from the window, or never started, leaves it nothing to show.
        for (phase in Phase.entries - setOf(Phase.Driving, Phase.Arrived)) {
            assertEquals(phase.name, Floating.Nothing, floatingOf(phase, paused = false))
        }
    }
}
