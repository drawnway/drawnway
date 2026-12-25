package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val NAMED = "Rue de Rivoli"

class StretchNameTest {
    /** A street to the east, and one that crosses its middle. */
    private val street = NAMED to listOf(Point(48.8600, 2.3300), Point(48.8600, 2.3400))
    private val crossing = "Rue du Louvre" to listOf(Point(48.8590, 2.3350), Point(48.8610, 2.3350))

    private fun nameOf(stretch: List<Point>) = nameAlong(stretch) { nearestRoadName(listOf(street, crossing), it, SAME_ROAD_M) }

    @Test
    fun aStretchHasTheNameOfTheRoadItFollowsAndNotOfOneItCrosses() {
        assertEquals(NAMED, nameOf(listOf(Point(48.8600, 2.3310), Point(48.8600, 2.3390))))
    }

    @Test
    fun aRoadWithNoNameDoesNotTakeThatOfTheRoadBesideIt() {
        // About 20 m to the north of the street with a name.
        assertNull(nameOf(listOf(Point(48.86018, 2.3310), Point(48.86018, 2.3390))))
    }
}
