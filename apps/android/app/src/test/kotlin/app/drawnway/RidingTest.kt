package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RidingTest {
    private val sizes = VehicleMeasure.entries.associateWith { it.range.start }
    private val car = Preferences(largeVehicle = LargeVehicle(on = false, measures = sizes))

    @Test
    fun aTruckIsRoutedWithItsSizeAndACarWithNone() {
        val truck = car.riding(RiddenVehicle.Car, large = true)
        assertNotNull(truck.largeVehicle.size)
        assertNull(truck.riding(RiddenVehicle.Car).largeVehicle.size)
    }

    @Test
    fun theSizesTypedAreThereWhenTheTruckIsChosenAgain() {
        val motorcycle = car.riding(RiddenVehicle.Car, large = true).riding(RiddenVehicle.Motorcycle)
        assertFalse(motorcycle.largeVehicle.on)
        assertEquals(sizes, motorcycle.riding(RiddenVehicle.Car, large = true).largeVehicle.measures)
    }
}
