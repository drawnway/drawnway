package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AlertTurnTest {
    private fun spoken(vararg distancesM: Double?): List<String> =
        distancesM
            .toList()
            .runningFold(AlertTurn()) { turn, meters -> turn.next(meters) }
            .drop(1)
            .map { it.spoken("Bump ahead") }

    @Test
    fun anAlertIsToldOnceWhileItComesNearer() {
        // A position moves back a little now and then.
        assertEquals(List(4) { "Bump ahead" }, spoken(300.0, 120.0, 135.0, null))
    }

    @Test
    fun anotherOfTheSameNameIsToldAgain() {
        val (first, second, nearer, third) = spoken(10.0, 200.0, 150.0, 260.0)
        assertNotEquals(first, second)
        assertEquals(second, nearer)
        assertEquals(first, third)
    }
}
