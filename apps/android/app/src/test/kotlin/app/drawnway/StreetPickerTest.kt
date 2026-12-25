package app.drawnway

import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedPlace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            ) = waiting?.await() ?: answers[from to to]
                ?: StreetPart.Found(RefusedPlace.Street(points = emptyList(), stretch = listOf(from, to), oneWay = oneWay))
        }
    private var waiting: CompletableDeferred<StreetPart>? = null
    private val answers = mutableMapOf<Pair<Point, Point>, StreetPart>()
    private val saved = mutableListOf<Pair<RefusedPlace, String?>>()
    private val streets =
        object : RefusedStreets {
            override suspend fun find(text: String) = error("not asked")

            override suspend fun whole(street: FoundPlace) = listOf(START)

            override suspend fun map(street: FoundPlace) = this@StreetPickerTest.street

            override val road = this@StreetPickerTest.street
        }
    private val picker =
        StreetPicker(CoroutineScope(Dispatchers.Unconfined), streets, add = { place, name -> saved.add(place to name) }, done = {}).apply {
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

    @Test
    fun `a stretch is marked on the map with no street searched for`() {
        picker.openRoad(START, "Rue de Rivoli")
        picker.tap(END, "Avenue Gabriel")

        val pick = checkNotNull(picker.pick.value)
        assertEquals(listOf(START, END), pick.part?.stretch)
        picker.save()
        // The name of the road where the stretch starts, which the driver pressed first.
        assertEquals("Rue de Rivoli", saved.single().second)
    }

    @Test
    fun `a stretch of a road with no name is saved with none`() {
        picker.openRoad(START, "Rue de Rivoli")
        picker.tap(END)
        picker.follows(null)

        picker.save()

        assertNull(saved.single().second)
    }

    @Test
    fun `a third tap starts another stretch with the name of its own road`() {
        picker.openRoad(null, null)
        picker.tap(START, "Rue de Rivoli")
        picker.tap(END, "Rue de Rivoli")
        picker.tap(END, "Avenue Gabriel")

        val pick = checkNotNull(picker.pick.value)
        assertEquals("Avenue Gabriel", pick.name)
        assertNull(pick.part)
        assertFalse(pick.canSave)
    }

    @Test
    fun `an answer for a stretch already left is not saved for the next one`() {
        val late = CompletableDeferred<StreetPart>()
        waiting = late
        picker.openRoad(START, null)
        picker.tap(END)
        picker.tap(END)
        late.complete(StreetPart.Found(RefusedPlace.Street(points = emptyList(), stretch = listOf(START, END), oneWay = false)))

        val pick = checkNotNull(picker.pick.value)
        assertNull(pick.part)
        assertFalse(pick.busy)
    }

    @Test
    fun `asking again after nobody answered brings the part`() {
        answers[START to END] = StreetPart.Unreachable
        picker.openRoad(START, null)
        picker.tap(END)
        assertEquals(StreetProblem.Unreachable, picker.pick.value?.problem)
        assertEquals(false, picker.pick.value?.canSave)

        answers.clear()
        picker.again()

        assertNull(picker.pick.value?.problem)
        assertEquals(
            listOf(START, END),
            picker.pick.value
                ?.part
                ?.stretch,
        )
    }
}
