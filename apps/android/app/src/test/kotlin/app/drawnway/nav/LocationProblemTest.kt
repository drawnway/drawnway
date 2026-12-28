package app.drawnway.nav

import app.drawnway.Problem
import org.junit.Assert.assertEquals
import org.junit.Test

class LocationProblemTest {
    @Test
    fun whatTheDriverHasToChangeFirstIsSaidFirst() {
        assertEquals(Problem.NoLocation, locationProblem(permitted = false, enabled = false, otherwise = Problem.NoPosition))
        assertEquals(Problem.LocationOff, locationProblem(permitted = true, enabled = false, otherwise = Problem.NoPosition))
        assertEquals(Problem.NoPosition, locationProblem(permitted = true, enabled = true, otherwise = Problem.NoPosition))
    }
}
