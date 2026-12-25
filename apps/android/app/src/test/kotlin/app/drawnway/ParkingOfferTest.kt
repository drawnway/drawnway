package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParkingOfferTest {
    private val seen = Point(-23.5614, -46.6559)

    @Test
    fun aTripStoppedOnTheWayOffersWhereTheVehicleWasLastSeen() {
        assertEquals(seen, parkingToOffer(demo = false, drivenM = 5_000.0, parked = null, lastSeen = seen))
    }

    @Test
    fun nothingIsOfferedWhenThePlaceIsKnownOrTheVehicleDidNotMove() {
        assertNull(parkingToOffer(demo = false, drivenM = 5_000.0, parked = seen, lastSeen = seen))
        assertNull(parkingToOffer(demo = false, drivenM = 0.0, parked = null, lastSeen = seen))
        assertNull(parkingToOffer(demo = true, drivenM = 5_000.0, parked = null, lastSeen = seen))
    }
}
