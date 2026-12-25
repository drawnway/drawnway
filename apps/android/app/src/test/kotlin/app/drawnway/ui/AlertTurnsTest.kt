package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AlertTurnsTest {
    @Test
    fun anAlertIsToldOnceWhileItComesNearer() {
        val turns = AlertTurns()
        val first = turns.spoken("Pothole ahead", 300.0)
        assertEquals("Pothole ahead", first)
        assertEquals(first, turns.spoken("Pothole ahead", 120.0))
        // A position moves back a little now and then.
        assertEquals(first, turns.spoken("Pothole ahead", 135.0))
        assertEquals(first, turns.spoken("Pothole ahead", null))
    }

    @Test
    fun anotherOfTheSameNameIsToldAgain() {
        val turns = AlertTurns()
        val first = turns.spoken("Pothole ahead", 10.0)
        val second = turns.spoken("Pothole ahead", 200.0)
        assertNotEquals(first, second)
        assertEquals(second, turns.spoken("Pothole ahead", 150.0))
        assertEquals(first, turns.spoken("Pothole ahead", 260.0))
    }
}
