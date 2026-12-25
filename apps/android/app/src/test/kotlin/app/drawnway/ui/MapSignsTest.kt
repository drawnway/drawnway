package app.drawnway.ui

import app.drawnway.core.NearbyKind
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
}
