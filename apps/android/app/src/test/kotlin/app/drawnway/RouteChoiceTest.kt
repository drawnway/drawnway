package app.drawnway

import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteStyle
import app.drawnway.core.VehicleKind
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteChoiceTest {
    private val chosen = Preferences(routeChoice = RouteChoice.FewerTurns, avoidHighways = true, avoidTolls = true)

    @Test
    fun theChoicesOfRoadRouteAreKept() {
        assertEquals(chosen, preferencesOf(chosen.toValues()))
        assertEquals(RouteOptions(RouteStyle.FEWER_TURNS, true, true, VehicleKind.CAR), chosen.routeOptions)
    }

    @Test
    fun aBackupFromBeforeThemLeavesThemAndANewerOneDecidesThem() {
        assertEquals(chosen, preferencesOf(emptyMap(), kept = chosen))
        val reset = preferencesOf(Preferences().toValues(), kept = chosen)
        assertEquals(RouteOptions(RouteStyle.COMFORTABLE, false, false, VehicleKind.CAR), reset.routeOptions)
    }
}
