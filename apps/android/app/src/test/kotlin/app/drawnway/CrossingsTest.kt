package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

private fun way(lng: Double) = RoadChoice(ByteArray(0), listOf(Point(0.0, 0.0), Point(0.0, lng)), 60.0, 100.0, false, false, emptyList())

class CrossingsTest {
    @Test
    fun countsBelongToTheRoutesTheyWereAskedFor() {
        val plan = RoadPlan(choices = listOf(way(1.0), way(2.0)))

        assertEquals(listOf(3, null), plan.counted(plan.choices, listOf(3, null)).unlit)
        assertEquals(emptyList<Int?>(), plan.counted(listOf(way(1.0), way(2.0)), listOf(3, 1)).unlit)
    }

    private fun counted(
        lng: Double,
        spots: Int?,
    ) = Counted(way(lng), emptyList(), spots?.let { count -> List(count) { Point(lng, it.toDouble()) } })

    /** The one with the fewest known, as the core picks with no limit to the detour. */
    private val fewest: suspend (List<Counted>) -> Int? = { routes ->
        routes
            .withIndex()
            .filter { it.value.spots != null }
            .minByOrNull {
                it.value.spots
                    .orEmpty()
                    .size
            }?.index
    }

    @Test
    fun theWayIsAskedForAgainAroundEverythingMetUntilNoneIsLeft() =
        runTest {
            val first = listOf(counted(1.0, 2), counted(2.0, 4))
            val answers = ArrayDeque(listOf(counted(3.0, 1), counted(4.0, 0)))
            val asked = mutableListOf<Int>()

            val found =
                fewerCrossings(first, bestOf = fewest) { spots ->
                    asked += spots.size
                    listOf(answers.removeFirst())
                }

            assertEquals(listOf(2, 3), asked)
            assertEquals(
                listOf(4.0, 1.0, 2.0),
                found.map {
                    it.choice.line
                        .last()
                        .lng
                },
            )
        }

    @Test
    fun withNoWayAroundTheRoutesStayAsTheyWere() =
        runTest {
            val first = listOf(counted(2.0, 4), counted(1.0, 2))
            var asked = 0

            val found =
                fewerCrossings(first, bestOf = fewest) {
                    asked++
                    emptyList()
                }

            assertEquals(1, asked)
            assertEquals(
                listOf(1.0, 2.0),
                found.map {
                    it.choice.line
                        .last()
                        .lng
                },
            )
        }

    @Test
    fun theRouteTheDriverPickedStaysPickedWhenABetterOneGoesFirst() {
        val routes = listOf(counted(1.0, 2), counted(2.0, 4))
        val plan = RoadPlan(choices = routes.map { it.choice }, selected = 1)
        val better = counted(3.0, 0)

        val next = plan.withRoutes(listOf(better) + routes)
        assertEquals(2, next.selected)
        assertEquals(listOf(0, 2, 4), next.unlit)
        // One nobody picked gives its place to the better one.
        assertEquals(0, plan.copy(selected = 0).withRoutes(listOf(better) + routes).selected)
    }

    @Test
    fun theRouteTheDriverPickedIsNotPushedOutOfTheList() {
        val routes = listOf(counted(1.0, 2), counted(2.0, 4), counted(3.0, 6))
        val plan = RoadPlan(choices = routes.map { it.choice }, selected = 2, unlit = listOf(2, 4, 6))

        val next = plan.withRoutes(listOf(counted(4.0, 0)) + routes.take(2))
        assertEquals(routes[2].choice, next.chosen)
        assertEquals(6, next.unlit.last())
    }
}
