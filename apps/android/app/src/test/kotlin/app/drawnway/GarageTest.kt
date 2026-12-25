package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class GarageTest {
    private val first =
        Preferences(
            shape = VehicleShape.Van,
            color = VehicleColor.Red,
            plate = "ABC1D23",
            largeVehicle = LargeVehicle(on = true, measures = mapOf(VehicleMeasure.Height to 2.5)),
            electricCar = ElectricCar(on = true, learned = listOf(1.1, 0.9)),
            aboard = Aboard.Two,
            tripCostPerKmMicros = 250_000,
        )

    private val two = first.addVehicle("Bike").copy(ridden = RiddenVehicle.Motorcycle, plate = "XYZ9K88")

    @Test
    fun `switching there and back loses nothing, plate and size included`() {
        val back = two.switchVehicle(0)
        assertEquals(VehicleSetup.of(first), VehicleSetup.of(back))
        assertEquals(VehicleSetup.of(two), VehicleSetup.of(back.switchVehicle(1)))
    }

    @Test
    fun `a new vehicle knows nothing of the plate or the battery of the one left`() {
        val added = first.addVehicle("Bike")
        assertEquals(VehicleSetup(), VehicleSetup.of(added))
        assertEquals(listOf("", "Bike"), added.garage.names)
    }

    @Test
    fun `a change of vehicle leaves the choices of the driver`() {
        assertEquals(TalkLevel.Less, two.copy(talk = TalkLevel.Less).switchVehicle(0).talk)
    }

    @Test
    fun `the garage comes back from the stored values`() {
        assertEquals(two.garage, preferencesOf(two.toValues()).garage)
    }

    @Test
    fun `values from before the garage leave the one kept`() {
        assertEquals(two.garage, preferencesOf(emptyMap(), kept = two).garage)
    }

    @Test
    fun `bad stored vehicles are left out and the place stays inside the list`() {
        val values =
            mapOf("garage_at" to "9", "garage_vehicle_0" to "no tab", "garage_vehicle_1" to "Old\tplate=\u0007\tridden_vehicle=Boat")
        val garage = preferencesOf(values).garage
        assertEquals(listOf(ParkedVehicle("Old")), garage.parked)
        assertEquals(1, garage.at)
    }

    @Test
    fun `no more than eight vehicles are kept`() {
        val full = (2..MAX_VEHICLES).fold(first) { now, number -> now.addVehicle("$number") }
        assertEquals(MAX_VEHICLES, full.garage.size)
        assertSame(full, full.addVehicle("one too many"))
        assertEquals(full.garage, preferencesOf(full.toValues()).garage)
    }

    @Test
    fun `the last vehicle cannot be removed`() {
        assertSame(first, first.removeVehicle(0))
    }

    @Test
    fun `removing the one in use takes another with its choices`() {
        val left = two.removeVehicle(1)
        assertEquals(VehicleSetup.of(first), VehicleSetup.of(left))
        assertEquals(1, left.garage.size)
    }

    @Test
    fun `removing a vehicle before the one in use keeps it in use`() {
        val left = two.removeVehicle(0)
        assertEquals(VehicleSetup.of(two), VehicleSetup.of(left))
        assertEquals(listOf("Bike"), left.garage.names)
    }

    @Test
    fun `renaming a parked vehicle keeps the one in use`() {
        val renamed = two.renameVehicle(0, "  Van  ")
        assertEquals(listOf("Van", "Bike"), renamed.garage.names)
        assertEquals(VehicleSetup.of(two), VehicleSetup.of(renamed))
    }
}
