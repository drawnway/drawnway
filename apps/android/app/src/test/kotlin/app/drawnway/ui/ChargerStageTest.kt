package app.drawnway.ui

import app.drawnway.R
import app.drawnway.WayBackProblem
import org.junit.Assert.assertEquals
import org.junit.Test

class ChargerStageTest {
    @Test
    fun `a driver who left the route is not told to leave it`() {
        assertEquals(ChargerStage.Going, chargerStage(atCharger = false, aheadM = 250.0, offRoute = true))
    }

    @Test
    fun `on the route the driver is told where to leave it, until that place is passed`() {
        assertEquals(ChargerStage.Leaves(250.0), chargerStage(atCharger = false, aheadM = 250.0, offRoute = false))
        assertEquals(ChargerStage.Going, chargerStage(atCharger = false, aheadM = 0.0, offRoute = false))
    }

    @Test
    fun `at the charger nothing else is said`() {
        assertEquals(ChargerStage.At, chargerStage(atCharger = true, aheadM = 250.0, offRoute = true))
    }

    @Test
    fun `a way that was not found is named for where it leads`() {
        assertEquals(R.string.ev_way_none, wayBackProblemText(WayBackProblem.NoWay, toCharger = true))
        assertEquals(R.string.way_back_none, wayBackProblemText(WayBackProblem.NoWay, toCharger = false))
    }
}
