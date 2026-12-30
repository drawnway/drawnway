package app.drawnway

import app.drawnway.core.FloodPlace
import app.drawnway.core.FloodStretch
import app.drawnway.core.Floods
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.StreetStretch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

private val DRY = Floods(emptyList(), 0.0, emptyList(), emptyList(), emptyList())

@OptIn(ExperimentalCoroutinesApi::class)
class FloodsOffTest {
    /** The places each question asked to keep off. */
    private val asked = mutableListOf<List<FloodPlace>>()
    private val floods = mutableMapOf<RoadChoice, Floods>()
    private val first = choice()
    private val second = choice()

    @Test
    fun aDryFirstRouteStaysAndNothingIsAsked() =
        runTest {
            floods[second] = wet(1.0)
            val answer = dry(listOf(first, second))

            assertEquals(listOf(first, second), answer.choices)
            assertEquals(emptyList<Any>(), asked)
        }

    @Test
    fun aDryOneOfThoseOfferedGoesFirstAndNoneIsTakenAway() =
        runTest {
            floods[first] = wet(1.0)
            val answer = dry(listOf(first, second))

            assertEquals(listOf(second, first), answer.choices)
            assertSame(second, answer.drier)
            assertSame(first, answer.wetter.single())
            // Kept off when the way is asked for again on the road.
            assertEquals(wet(1.0).places, answer.floods)
            assertEquals(emptyList<Any>(), asked)
        }

    @Test
    fun whenAllFloodAWayOffThePlacesIsAskedForAndPutBeforeThem() =
        runTest {
            floods[first] = wet(1.0)
            floods[second] = wet(2.0)
            val around = choice()
            val answer = dry(listOf(first, second), routes(around))

            assertEquals(listOf(around, first, second), answer.choices)
            assertEquals(listOf(wet(1.0).places + wet(2.0).places), asked)
        }

    @Test
    fun aWayAroundThatFloodsElsewhereIsAskedForOnceMoreOffBoth() =
        runTest {
            floods[first] = wet(1.0)
            val next = choice().also { floods[it] = wet(2.0) }
            val last = choice()
            val answer = dry(listOf(first), routes(next), routes(last))

            assertEquals(listOf(last, first), answer.choices)
            assertEquals(listOf(wet(1.0).places, wet(1.0).places + wet(2.0).places), asked)
        }

    @Test
    fun withNoWayAroundOrAnAbsurdOneTheRoutesStayAsTheyAre() =
        runTest {
            floods[first] = wet(1.0)

            val alone = dry(listOf(first), PlanAnswer.Failed(Problem.NoRoad))
            assertEquals(listOf(first), alone.choices)
            assertNull(alone.drier)
            assertEquals(listOf(first), dry(listOf(first), routes(choice(seconds = 9_000.0))).choices)
        }

    @Test
    fun aRouteIsCalledDrierOnlyThanThoseInTheList() =
        runTest {
            floods[first] = wet(1.0)
            floods[second] = wet(1.0)
            // Floods for longer than both, so it is not offered.
            val worse = choice().also { floods[it] = wet(2.0).copy(floodedM = 900.0) }
            val answer = dry(listOf(first, second), routes(worse), routes(worse))

            assertEquals(listOf(first, second), answer.choices)
            assertNull(answer.drier)
        }

    @Test
    fun onTheRoadAWayAlongAStreetToAvoidGivesWayToOneThatOnlyFloods() =
        runTest {
            val avoided = StreetStretch("Rue Royale", Point(0.0, 0.0))
            val along = routes(choice().copy(stillAlong = listOf(avoided)))
            val clear = routes(first)
            val failed = PlanAnswer.Failed(Problem.NoRoad)

            assertSame(clear, dryOrClear(along, 600.0) { clear })
            assertSame(along, dryOrClear(along, 600.0) { routes(second.copy(stillAlong = listOf(avoided))) })
            assertSame(along, dryOrClear(along, 600.0) { failed })
            assertSame(failed, dryOrClear(null, 600.0) { failed })
            assertSame(clear, dryOrClear(clear, 600.0) { routes(second) })
            // A dry way in hand does not wait for ever to be compared.
            assertSame(clear, dryOrClear(clear, 600.0) { delay(60_000).let { failed } })
            assertEquals(4_000L, testScheduler.currentTime)
        }

    @Test
    fun onTheRoadALongDetourGivesWayToTheUsualWay() =
        runTest {
            val far = routes(choice(seconds = 9_000.0))
            val usual = routes(first)

            assertSame(usual, dryOrClear(far, 600.0) { usual })
            // It is waited for, however long the answer takes.
            assertSame(usual, dryOrClear(far, 600.0) { delay(5_000).let { usual } })
            // The quickest of the usual ways counts, wherever it stands.
            val curvy = routes(choice(seconds = 720.0), choice(seconds = 600.0))
            assertSame(curvy, dryOrClear(routes(choice(seconds = 1_300.0)), 600.0) { curvy })
            // The usual way takes as long from here, and with none the detour is better than nothing.
            assertSame(far, dryOrClear(far, 600.0) { routes(choice(seconds = 8_000.0)) })
            assertSame(far, dryOrClear(far, 600.0) { PlanAnswer.Failed(Problem.NoRoad) })
        }

    @Test
    fun aDriverWhoPickedAWayThatFloodsIsNotLedOffIt() {
        val places = wet(1.0).places
        val plan = RoadPlan(choices = listOf(first, second), wetter = listOf(second), floods = places)

        assertEquals(places, plan.floodsToKeepOff())
        assertEquals(places, plan.picking(0).floodsToKeepOff())
        assertEquals(emptyList<FloodPlace>(), plan.picking(1).floodsToKeepOff())
    }

    @Test
    fun theLeastFloodingIsNotSaidOfOneThatADetourTooLongBeats() =
        runTest {
            val long = choice(seconds = 2_000.0)
            val worse = choice()
            floods[first] = wet(1.0)
            floods[long] = wet(1.0).copy(floodedM = 100.0)
            floods[worse] = wet(1.0).copy(floodedM = 500.0)
            val answer = dry(listOf(first, long, worse), PlanAnswer.Failed(Problem.NoRoad))

            assertEquals(listOf(first, long, worse), answer.choices)
            // Who picks the first one knows it floods more than the long one.
            assertEquals(listOf(first, worse), answer.wetter)
            assertNull(answer.drier)
        }

    @Test
    fun whereNothingIsKnownTheAnswerIsTheOneGiven() =
        runTest {
            val answer = routes(first)

            assertSame(answer, driestFirst(answer, { _, _ -> null }) { error("not to be asked") })
        }

    @Test
    fun nothingIsLookedForWithTheSwitchOffOrOnTheRoad() =
        runTest {
            val on = UiState(preferences = Preferences(onlineLookups = true))
            for ((state, looks) in listOf(
                on to true,
                on.copy(preferences = on.preferences.copy(avoidFloods = false)) to false,
                on.copy(preferences = on.preferences.copy(onlineLookups = false)) to false,
                on.copy(phase = Phase.Driving) to false,
            )) {
                val off = FloodsOff(MutableStateFlow(state)) { ways -> ways.map { WayFloods(it.line, DRY) } }
                assertEquals(if (looks) listOf(DRY) else null, off.on(listOf(first), base = second))
            }
        }

    @Test
    fun theRoutesDoNotWaitForASlowForecast() =
        runTest {
            val off =
                FloodsOff(MutableStateFlow(UiState(preferences = Preferences(onlineLookups = true)))) {
                    delay(60_000)
                    error("too late")
                }

            assertNull(off.on(listOf(first), base = null))
            assertEquals(4_000L, testScheduler.currentTime)
        }

    @Test
    fun theWeatherOfAWayAroundIsThatOfTheFirstRouteWhichIsKnown() =
        runTest {
            floods[first] = wet(1.0)
            val lines = mutableListOf<List<List<Point>>>()
            val off =
                FloodsOff(MutableStateFlow(UiState(preferences = Preferences(onlineLookups = true)))) { ways ->
                    lines += ways.map { it.line }
                    ways.map { way -> WayFloods(way.line, if (way.line === first.line) wet(1.0) else DRY) }
                }
            val answer = driestFirst(routes(first), off::on) { routes(second) }

            assertEquals(listOf(second, first), answer.choices)
            assertSame(first.line, lines.last().first())
            assertSame(second, off.driestOf(listOf(first, second), base = first)?.choice)
        }

    private suspend fun dry(
        choices: List<RoadChoice>,
        vararg around: PlanAnswer,
    ): PlanAnswer.Routes {
        asked.clear()
        return driestFirst(routes(*choices.toTypedArray()), { some, _ -> some.map { floods[it] ?: DRY } }) { places ->
            asked += places
            around[asked.size - 1]
        }
    }

    private fun routes(vararg choices: RoadChoice) = PlanAnswer.Routes(choices.toList(), emptyList(), emptyList())

    private fun wet(lat: Double): Floods {
        val at = Point(lat, 0.0)
        return Floods(
            listOf(FloodStretch(100.0, 400.0)),
            300.0,
            listOf(at),
            listOf(FloodPlace(listOf(at, at), false, 0u, listOf(at))),
            emptyList(),
        )
    }

    private fun choice(seconds: Double = 600.0) =
        // Told apart by its file.
        RoadChoice(byteArrayOf(), listOf(Point(0.0, 0.0), Point(0.0, 0.1)), seconds, 10_000.0, false, false, emptyList())
}
