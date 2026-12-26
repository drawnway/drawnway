package app.drawnway

import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

private fun lot(name: String) = PlacePin(Point(name.length.toDouble(), 1.0), name)

private fun found(pin: PlacePin) = NearbyPlace(pin.name, NearbyKind.PARKING, pin.point, 10.0, 10.0, null, null, null, null)

class ParkingHuntTest {
    private val place = PlacePin(Point(0.0, 0.0), "Museum")
    private val lots = listOf(lot("a"), lot("bb"), lot("ccc"))

    @Test
    fun aRouteToACarParkWithNoNameIsCalledAfterThePlaceItIsFor() {
        val unnamed = PlacePin(Point(1.0, 2.0), null)
        val plan = RoadPlan(destination = place).parkingAt(unnamed, emptyList())
        assertEquals("Museum", plan?.nameTo(unnamed))
        assertEquals("a", plan?.nameTo(lots[0]))
        assertEquals("1.00000, 2.00000", RoadPlan().nameTo(unnamed))
    }

    @Test
    fun aFullCarParkLeadsToTheNextAndThePlaceIsKept() {
        val first = RoadPlan(destination = place).parkingAt(lots[0], lots.drop(1))
        val second = first?.nextLot()
        val third = second?.nextLot()

        assertEquals(lots[1], second?.destination)
        assertEquals(place, third?.hunt?.place)
        assertEquals(lots[2], third?.destination)
        assertNull(third?.nextLot())
    }

    @Test
    fun aCarParkKnownToBeClosedIsNotTried() {
        val open = mapOf(lots[1].point to false)

        assertEquals(listOf(lots[2]), lotsAfter(lots[0].point, lots.map(::found), open))
    }

    @Test
    fun aTripWithNoRouteOfOursIsNotMoved() {
        assertFalse(UiState(phase = Phase.Driving).canPark())
        assertFalse(UiState(phase = Phase.Ready).canPark())
        assertNull(RoadPlan().parkingAt(lots[0], emptyList()))
    }
}
