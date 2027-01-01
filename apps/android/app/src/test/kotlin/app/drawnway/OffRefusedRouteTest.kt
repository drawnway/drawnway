package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class OffRefusedRouteTest {
    private val asked = mutableListOf<String>()
    private val spot = RefusedEntry(1u, "Corner", true, RefusedPlace.Spot(Point(48.86, 2.35)))

    /** A list whose spot is gone past by each answer, until the request has closed this [many] roads. */
    private fun TestScope.list(
        many: Int,
        vararg entries: RefusedEntry = arrayOf(spot),
    ) = OffRefused(
        refused = { entries.toList() },
        passed = { body, _, _ -> "$body+".takeIf { body.count { it == '+' } < many } },
        compute = StandardTestDispatcher(testScheduler),
    )

    private suspend fun OffRefused.ask(vararg answers: RoadAnswer): RoadAnswer =
        route("way") {
            asked += it
            answers[asked.lastIndex]
        }

    @Test
    fun `the other carriageway is closed too when the route takes it`() =
        runTest {
            val clear = RoadAnswer(byteArrayOf(2))

            assertSame(clear, list(many = 1).ask(RoadAnswer(byteArrayOf(1)), clear))
            assertEquals(listOf("way", "way+"), asked)
        }

    @Test
    fun `a way past the spot is better than none`() =
        runTest {
            val past = RoadAnswer(byteArrayOf(1))

            assertSame(past, list(many = 1).ask(past, RoadAnswer(problem = RoadProblem.NoWay)))
        }

    @Test
    fun `it is asked three times at most`() =
        runTest {
            list(many = 9).ask(*Array(4) { RoadAnswer(byteArrayOf(it.toByte())) })

            assertEquals(listOf("way", "way+", "way++"), asked)
        }

    @Test
    fun `with no spot on the list it is asked once`() =
        runTest {
            val area = spot.copy(place = RefusedPlace.Area(List(3) { Point(48.86, 2.35 + it) }))

            list(many = 1, area).ask(RoadAnswer(byteArrayOf(1)))

            assertEquals(listOf("way"), asked)
        }
}
