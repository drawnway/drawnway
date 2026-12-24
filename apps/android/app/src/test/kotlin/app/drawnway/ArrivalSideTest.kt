package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArrivalSideTest {
    // A short synthetic street eastward along the equator, about 111 m.
    private val east = listOf(Point(0.0, 0.0), Point(0.0, 0.001))

    @Test
    fun theSideIsToldAsSeenArriving() {
        assertEquals(ArrivalSide.Left, arrivalSide(east, Point(0.0001, 0.001)))
        assertEquals(ArrivalSide.Right, arrivalSide(east, Point(-0.0001, 0.001)))
        // The same street driven west.
        assertEquals(ArrivalSide.Right, arrivalSide(east.reversed(), Point(0.0001, 0.0)))
    }

    @Test
    fun nothingIsSaidWhenItCannotBeTold() {
        // On the road, straight ahead, too far off, and lines with no heading.
        assertNull(arrivalSide(east, Point(0.00001, 0.001)))
        assertNull(arrivalSide(east, Point(0.0, 0.0012)))
        assertNull(arrivalSide(east, Point(0.002, 0.001)))
        assertNull(arrivalSide(emptyList(), Point(0.0001, 0.001)))
        assertNull(arrivalSide(listOf(Point(0.0, 0.001)), Point(0.0001, 0.001)))
    }
}
