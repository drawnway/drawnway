package app.drawnway

import app.drawnway.core.OwnToll
import app.drawnway.core.Point
import app.drawnway.core.TollSum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnTollsTest {
    private val plaza = Point(-23.5, -46.9)
    private val paid = OwnToll(plaza, TollSum(14.4, "BRL"), "2026-12")

    @Test
    fun aPriceTypedAgainAtTheSamePlazaTakesThePlaceOfTheOneBefore() {
        val beside = Point(plaza.lat + 0.0005, plaza.lng)
        val far = OwnToll(Point(-23.0, -47.2), TollSum(9.0, "BRL"), "2026-11")

        val next = listOf(paid, far).pricedAt(beside, TollSum(15.0, "BRL"), "2027-01")

        assertEquals(listOf(far, OwnToll(beside, TollSum(15.0, "BRL"), "2027-01")), next)
        assertEquals(listOf(far), next.pricedAt(plaza, null, "2027-02"))
    }

    @Test
    fun thePricesAreKeptWithTheChoicesAndABadOneSpoilsNoOther() {
        val chosen = Preferences(ownTolls = listOf(paid))
        val back = Preferences().withTrips(buildMap { putTrips(chosen) }, Preferences())
        assertEquals(listOf(paid), back.ownTolls)

        assertEquals(listOf(paid), ownTollsOf("x;1,2,NaN,BRL,2026-01;" + listOf(paid).asText() + ";1,2,3"))
        assertEquals(emptyList<OwnToll>(), ownTollsOf(""))
        // A backup from before the prices leaves them.
        assertEquals(listOf(paid), Preferences().withTrips(emptyMap(), chosen).ownTolls)
    }

    @Test
    fun aKilometerHasAPriceOnlyInTheMoneyOfACountry() {
        val cost = Preferences(tripCostPerKmMicros = 620_000, country = "BR")

        assertEquals(TollSum(0.62, "BRL"), cost.aKilometer)
        assertNull(cost.copy(country = "").aKilometer)
        assertNull(cost.copy(tripCostPerKmMicros = null).aKilometer)
    }
}
