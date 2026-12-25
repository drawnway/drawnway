package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

private val STREET = Point(48.8584, 2.2945)
private val DOOR = Point(48.8606, 2.3376)

class CarLeftTest {
    private val left = CarLeft()

    private fun parkedOnTheStreet() {
        left.saw(STREET, 12.0)
        left.saw(STREET, 0.0)
        left.soundGone()
    }

    @Test
    fun `the car is where its sound went away, not where the driver walked to`() {
        parkedOnTheStreet()
        left.saw(DOOR, 1.4)
        assertEquals(STREET, left.at)
    }

    @Test
    fun `sound lost while moving is a bad connection`() {
        left.saw(STREET, 12.0)
        left.soundGone()
        assertEquals(null, left.at)
    }

    @Test
    fun `headphones taken off on a walk are no car`() {
        left.saw(STREET, 1.4)
        left.soundGone()
        assertEquals(null, left.at)
    }

    @Test
    fun `a fix with no speed does not tell that the car stood`() {
        left.saw(STREET, 12.0)
        left.saw(STREET, null)
        left.soundGone()
        assertEquals(null, left.at)
    }

    @Test
    fun `sound that comes back or driving on takes the car along`() {
        parkedOnTheStreet()
        left.soundBack()
        assertEquals(null, left.at)

        parkedOnTheStreet()
        left.saw(DOOR, 9.0)
        assertEquals(null, left.at)
    }

    @Test
    fun `a new trip knows nothing of the last one`() {
        parkedOnTheStreet()
        left.reset()
        assertEquals(null, left.at)
        left.soundGone()
        assertEquals(null, left.at)
    }

    @Test
    fun `what the sound told wins at the end of a trip, and never in a demo`() {
        assertEquals(STREET, parkedAfterArrival(null, demo = false, at = DOOR, before = DOOR, left = STREET))
        assertEquals(STREET, parkedAfterStop(null, demo = false, goingTo = DOOR, drivenM = 2_000.0, left = STREET))
        assertEquals(DOOR, parkedAfterStop(DOOR, demo = true, goingTo = null, drivenM = 2_000.0, left = STREET))
    }
}
