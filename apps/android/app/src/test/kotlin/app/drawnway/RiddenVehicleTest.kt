package app.drawnway

import app.drawnway.core.VehicleKind
import org.junit.Assert.assertEquals
import org.junit.Test

class RiddenVehicleTest {
    private val rider = Preferences(ridden = RiddenVehicle.Motorcycle)

    @Test
    fun theKindRiddenIsToldToTheCore() {
        assertEquals(VehicleKind.CAR, Preferences().routeOptions.vehicleKind)
        assertEquals(VehicleKind.MOTORCYCLE, rider.routeOptions.vehicleKind)
        assertEquals(VehicleKind.SCOOTER, Preferences(ridden = RiddenVehicle.Scooter).routeOptions.vehicleKind)
    }

    @Test
    fun theKindRiddenIsKeptAndABackupFromBeforeItLeavesItAlone() {
        assertEquals(rider, preferencesOf(rider.toValues()))
        assertEquals(rider, preferencesOf(emptyMap(), kept = rider))
        assertEquals(Preferences(), preferencesOf(Preferences().toValues(), kept = rider))
        assertEquals(emptySet<String>(), rider.toValues().keys - PREFERENCE_KEYS.toSet())
    }
}
