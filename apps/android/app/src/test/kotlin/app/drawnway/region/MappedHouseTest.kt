package app.drawnway.region

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MappedHouseTest {
    /** Numbers 1, 150 and 152 of a street, as `places.py` of the region builder packs them. */
    private val street =
        byteArrayOf(1, -95, -58, -97, 2, -63, -55, -71, 4, -107, 1, -59, 1, -78, 2, 2, 20, 20)

    @Test
    fun aHouseIsFoundByItsNumber() {
        assertEquals(MappedHouse("1", Point(-23.55601, -46.65953)), houseIn(street, 1))
        assertEquals(MappedHouse("150", Point(-23.557, -46.658)), houseIn(street, 150))
        assertEquals(MappedHouse("152", Point(-23.5569, -46.6579)), houseIn(street, 152))
    }

    @Test
    fun aNumberTheRegisterLacksGivesTheNearestOne() {
        assertEquals("1", houseIn(street, 20)?.number)
        assertEquals("152", houseIn(street, 9_000)?.number)
    }

    @Test
    fun aDamagedListGivesWhatCameBeforeTheDamage() {
        assertNull(houseIn(ByteArray(0), 1))
        assertNull(houseIn(ByteArray(40) { -1 }, 1))
        assertEquals("1", houseIn(street.copyOf(street.size - 8), 152)?.number)
    }

    @Test
    fun theVeryNumberWinsAndTheMapGoesFirst() {
        val map = { number: String? -> MappedHouse(number, Point(1.0, 1.0)) }
        val register = { number: String -> MappedHouse(number, Point(2.0, 2.0)) }
        assertEquals(map("150"), nearerHouse("150", map("150"), register("150")))
        assertEquals(register("150"), nearerHouse("150", map("148"), register("150")))
        assertEquals(register("148"), nearerHouse("150", map(null), register("148")))
        assertEquals(map("148"), nearerHouse("150", map("148"), register("152")))
        assertEquals(map(null), nearerHouse(null, map(null), register("152")))
    }
}
