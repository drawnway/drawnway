package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FuelUseTest {
    @Test
    fun theSameCarCostsTheSameHoweverItsUseIsTold() {
        // 10 km with a liter at 6 is 0.60 a kilometer.
        assertEquals(600_000L, FuelUse.KmPerLiter.costPerKm(10.0, 6.0))
        assertEquals(600_000L, FuelUse.LitersPer100Km.costPerKm(10.0, 6.0))
        // 10 km with a liter is 23.52 miles with a US gallon, which costs 22.71, and 28.25 with one of the UK.
        assertEquals(600_000.0, checkNotNull(FuelUse.MpgUs.costPerKm(23.5215, 22.7125)).toDouble(), 100.0)
        assertEquals(600_000.0, checkNotNull(FuelUse.MpgUk.costPerKm(28.2481, 6.0)).toDouble(), 100.0)
        assertEquals(150_000L, FuelUse.KwhPer100Km.costPerKm(15.0, 1.0))
    }

    @Test
    fun nothingIsWorkedOutFromNoUseOrNoPrice() {
        assertNull(FuelUse.KmPerLiter.costPerKm(0.0, 6.0))
        assertNull(FuelUse.LitersPer100Km.costPerKm(10.0, 0.0))
    }

    @Test
    fun theUseIsAskedForAsTheCountryTellsIt() {
        assertEquals(FuelUse.KmPerLiter, Preferences(country = "BR").usualFuelUse())
        assertEquals(FuelUse.LitersPer100Km, Preferences(country = "ES").usualFuelUse())
        assertEquals(FuelUse.MpgUs, Preferences(country = "US").usualFuelUse())
        assertEquals(FuelUse.KwhPer100Km, Preferences(country = "US", electricCar = ElectricCar(on = true)).usualFuelUse())
    }
}
