package app.drawnway

import app.drawnway.core.FoundPlace
import app.drawnway.core.HousePlace
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class HouseNumbersTest {
    private val middle = Point(1.0, 1.0)
    private val door = Point(1.1, 1.1)
    private val streets = listOf(FoundPlace("Long Street", "North", middle), FoundPlace("Long Street", "South", middle))

    private fun shown(placed: HousePlace?) = numbered(streets, "12A", placed).map { Triple(it.name, it.point, it.approximate) }

    @Test
    fun `a house the map has is at its door and the other streets are only about there`() {
        val expected = listOf(Triple("Long Street, 12A", door, false), Triple("Long Street, 12A", middle, true))
        assertEquals(expected, shown(HousePlace(door, isKnown = true)))
    }

    @Test
    fun `a house worked out from others says that it is about there`() {
        assertEquals(Triple("Long Street, 12A", door, true), shown(HousePlace(door, isKnown = false)).first())
    }

    @Test
    fun `with nobody to ask the number typed is kept all the same`() {
        assertEquals(List(2) { Triple("Long Street, 12A", middle, true) }, shown(null))
    }
}
