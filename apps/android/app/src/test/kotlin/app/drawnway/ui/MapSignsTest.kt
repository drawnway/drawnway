package app.drawnway.ui

import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapSignsTest {
    @Test
    fun `a layer with several signs answers by the image tapped`() {
        assertEquals(MapSign.Crossing, signOf("dw-crossings-layer", null))
        assertEquals(MapSign.Fuel, signOf("dw-nearby-layer", "dw-nearby-FUEL"))
        assertEquals(MapSign.Food, signOf("dw-nearby-layer", "dw-nearby-FOOD"))
        assertNull(signOf("dw-nearby-layer", null))
        assertNull(signOf("road-numbers", null))
    }

    @Test
    fun `every kind of place found on the way has a name`() {
        for (kind in NearbyKind.entries) assertEquals(kind.name, signOf("dw-nearby-layer", "dw-nearby-$kind")?.name?.uppercase())
    }

    @Test
    fun `a tap on a sign finds the place of the list it stands for`() {
        val near = NearbyPlace("Near", NearbyKind.PARKING, Point(48.86, 2.33), 0.0, 40.0, null, null, null)
        val far = NearbyPlace("Far", NearbyKind.PARKING, Point(48.87, 2.33), 0.0, 40.0, null, null, null)

        assertEquals(far, listOf(near, far).signedAt(Point(48.870004, 2.330003), null))
        // The list changed since the map was drawn.
        assertNull(listOf(near).signedAt(Point(48.87, 2.33), 0))
        assertNull(emptyList<NearbyPlace>().signedAt(Point(48.87, 2.33), 0))
    }

    @Test
    fun `of two places at one spot the tap finds the one whose sign it is`() {
        val garage = NearbyPlace("Garage", NearbyKind.PARKING, Point(48.86, 2.33), 0.0, 40.0, null, null, null)
        val both = listOf(garage, garage.copy(name = "Under it"))

        assertEquals("Under it", both.signedAt(garage.position, 1)?.name)
        // The place that was there in the list drawn is another one now.
        assertEquals(garage, both.signedAt(garage.position, 7))
    }
}
