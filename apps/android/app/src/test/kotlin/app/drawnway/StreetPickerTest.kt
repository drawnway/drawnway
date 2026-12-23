package app.drawnway

import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val START = Point(48.8606, 2.3376)
private val END = Point(48.8650, 2.3300)

class StreetPickerTest {
    private val street =
        object : StreetPlaces {
            override val numbers = 1u..90u

            override suspend fun at(number: UInt) = mapOf(1u to START, 90u to END)[number]

            override suspend fun part(
                from: Point,
                to: Point,
                oneWay: Boolean,
            ) = RefusedPlace.Street(points = emptyList(), stretch = listOf(from, to), oneWay = oneWay)
        }
    private val streets =
        object : RefusedStreets {
            override suspend fun find(text: String) = error("not asked")

            override suspend fun whole(street: FoundPlace) = listOf(START)

            override suspend fun map(street: FoundPlace) = StreetLookup.Found(this@StreetPickerTest.street)
        }
    private val picker =
        StreetPicker(CoroutineScope(Dispatchers.Unconfined), streets, add = { _, _ -> true }, done = {}).apply {
            open(FoundPlace("Rue de Rivoli", "Paris", START))
            choose(partial = true)
        }

    @Test
    fun `house numbers mark a part and bring both of its ends into view`() {
        picker.numbers(1u, 90u)

        val pick = checkNotNull(picker.pick.value)
        assertEquals(listOf(START, END), pick.look)
        assertEquals(listOf(START, END), pick.part?.stretch)
    }

    @Test
    fun `a number the street does not have marks nothing`() {
        picker.numbers(1u, 500u)

        val pick = checkNotNull(picker.pick.value)
        assertEquals(StreetProblem.NoNumber(500u), pick.problem)
        assertNull(pick.part)
    }
}
