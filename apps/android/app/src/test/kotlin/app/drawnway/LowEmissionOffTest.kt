package app.drawnway

import app.drawnway.core.EmissionZone
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

// Public places of Paris.
private val INNER = listOf(Point(48.85, 2.33), Point(48.86, 2.33), Point(48.86, 2.34))
private val OUTER = listOf(Point(48.80, 2.25), Point(48.90, 2.25), Point(48.90, 2.42))

class LowEmissionOffTest {
    private val asked = mutableListOf<List<List<Point>>>()
    private val first = choice()
    private val second = choice()
    private val other = choice()

    /** The zones that hold a place of the trip. */
    private var holding = emptyList<List<Point>>()

    @Test
    fun aRouteOutsideTheZonesIsKeptAndNoOtherIsAskedFor() =
        runTest {
            val answer = off(listOf(first, second), listOf(zone(INNER, 0u)))

            assertEquals(listOf(second), answer.choices)
            assertNull(answer.notice)
            assertEquals(emptyList<Any>(), asked)
        }

    /** Who lives in one zone still keeps out of the next. */
    @Test
    fun aZoneTheTripBeginsInDoesNotHideAnother() =
        runTest {
            val home = zone(OUTER, 0u, 1u).copy(avoidable = false)
            val answer = off(listOf(first, second), listOf(home, zone(INNER, 0u)))

            assertEquals(listOf(second), answer.choices)
            assertEquals(Problem.LowEmissionInside, answer.notice)
        }

    @Test
    fun whenAllEnterAZoneAWayAroundItIsTakenAndRemembered() =
        runTest {
            val answer = off(listOf(first), listOf(zone(INNER, 0u)), emptyList(), around = routes(other))

            assertEquals(listOf(other), answer.choices)
            assertEquals(listOf(INNER), answer.lowEmission)
            assertNull(answer.notice)
        }

    @Test
    fun aWayAroundThatEntersTheNextZoneIsAskedForOnceMoreOutOfBoth() =
        runTest {
            off(listOf(first), listOf(zone(INNER, 0u)), listOf(zone(OUTER, 0u)), emptyList(), around = routes(other))

            assertEquals(listOf(listOf(INNER), listOf(INNER, OUTER)), asked)
        }

    @Test
    fun withNoWayAroundTheRouteIsGivenAndSaysWhy() =
        runTest {
            val told =
                mapOf(
                    Problem.InsideZone to Problem.LowEmissionInside,
                    Problem.ZoneNeedsRegion to Problem.LowEmissionNeedsRegion,
                    Problem.NoRoadAround to Problem.LowEmissionNoWay,
                )
            for ((problem, notice) in told) {
                val answer = off(listOf(first), listOf(zone(INNER, 0u)), around = PlanAnswer.Failed(problem))
                assertEquals(listOf(first), answer.choices)
                assertEquals(notice, answer.notice)
            }
        }

    @Test
    fun theZoneOfTheDestinationIsEnteredAndTheOneOnTheWayIsNot() =
        runTest {
            holding = listOf(OUTER)
            val both = listOf(zone(INNER, 0u), zone(OUTER, 0u).copy(avoidable = false))
            val held = zone(OUTER, 0u).copy(avoidable = false)
            val answer = off(listOf(first), both, listOf(held), around = routes(other))

            assertEquals(listOf(other), answer.choices)
            assertEquals(listOf(INNER), answer.lowEmission)
            assertEquals(listOf(listOf(INNER)), asked)
            assertEquals(Problem.LowEmissionInside, answer.notice)
        }

    @Test
    fun aZoneWithNoKnownBoundaryIsToldAndNotAskedAbout() =
        runTest {
            val answer = off(listOf(first), listOf(EmissionZone(emptyList(), listOf(0u), avoidable = true)))

            assertEquals(Problem.LowEmissionNoWay, answer.notice)
            assertEquals(emptyList<Any>(), asked)
        }

    @Test
    fun aTripInsideAZoneIsNotToldThatNoWayAroundWasFound() =
        runTest {
            val inside = EmissionZone(emptyList(), listOf(0u), avoidable = false)

            assertEquals(Problem.LowEmissionInside, off(listOf(first), listOf(inside)).notice)
            assertEquals(emptyList<Any>(), asked)
        }

    @Test
    fun afterTheLastTryAZoneThatHoldsAnEndIsNamedAsThat() =
        runTest {
            val inside = EmissionZone(emptyList(), listOf(0u), avoidable = false)
            val found = arrayOf(listOf(zone(INNER, 0u), inside), listOf(zone(OUTER, 0u), inside), listOf(inside))

            assertEquals(Problem.LowEmissionInside, off(listOf(first), *found, around = routes(other)).notice)
        }

    @Test
    fun whenTheMapCannotBeAskedItIsSaid() =
        runTest {
            val answer = off(listOf(first), null)

            assertEquals(listOf(first), answer.choices)
            assertEquals(Problem.LowEmissionUnknown, answer.notice)
        }

    @Test
    fun aWayFoundLaterIsOfferedOnlyWhenItIsKnownToStayOut() {
        assertEquals(listOf(second), listOf(first, second).surelyOutside(listOf(zone(INNER, 0u))))
        assertEquals(emptyList<RoadChoice>(), listOf(first, second).surelyOutside(null))
    }

    @Test
    fun withNoZoneTheAnswerStaysAsItIs() =
        runTest {
            val routes = routes(first)

            assertSame(routes, offEmissionZones(routes, { emptyList() }, { it }) { error("nothing to go around") })
        }

    /** Each of [found] is what the map says of one answer, in turn. */
    private suspend fun off(
        choices: List<RoadChoice>,
        vararg found: List<EmissionZone>?,
        around: PlanAnswer = PlanAnswer.Failed(Problem.NoRoad),
    ): PlanAnswer.Routes {
        val answers = found.iterator()
        return offEmissionZones(routes(*choices.toTypedArray()), { answers.next() }, { it - holding.toSet() }) {
            asked += it
            around
        }
    }

    private fun zone(
        outline: List<Point>,
        vararg routes: UInt,
    ) = EmissionZone(listOf(outline), routes.toList(), avoidable = true)

    private fun routes(vararg choices: RoadChoice) = PlanAnswer.Routes(choices.toList(), emptyList(), emptyList())

    private fun choice() = RoadChoice(byteArrayOf(), OUTER, 1_000.0, 100.0, false, false, emptyList())
}
