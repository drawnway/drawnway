package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteProblem
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteCheckerTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val line = listOf(Point(0.0, 0.0), Point(0.0, 0.1))
    private val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = line, id = "a")
    private val state = MutableStateFlow(UiState(route = route, phase = Phase.Ready))
    private val problem = RouteProblem(ProblemKind.NO_ROAD, 100.0, 200.0, Point(0.0, 0.05), null, line)

    private var online = true
    private var broken = false
    private var matched = 0
    private var answer = CompletableDeferred(RoadAnswer(byteArrayOf(1)))
    private val opened = mutableListOf<ByteArray>()

    private val core =
        object : CheckCore {
            override suspend fun request(
                file: ByteArray,
                reversed: Boolean,
            ): String = "match"

            override suspend fun read(
                file: ByteArray,
                reversed: Boolean,
                answer: ByteArray,
            ): RouteCheck {
                if (broken) throw CoreException.NoRoute()
                return RouteCheck(listOf(problem), 900.0, 900.0, true)
            }

            override suspend fun fixRequest(
                file: ByteArray,
                reversed: Boolean,
                problem: RouteProblem,
                options: RouteOptions,
            ): String = "way"

            override suspend fun fix(
                file: ByteArray,
                reversed: Boolean,
                problem: RouteProblem,
                answer: ByteArray,
                name: String,
            ): ByteArray = name.encodeToByteArray()
        }

    private val checker =
        RouteChecker(
            state,
            scope,
            dispatcher,
            core,
            CheckServices(
                online = { online },
                file = { byteArrayOf(0) },
                match = {
                    matched++
                    answer.await()
                },
                way = { answer.await() },
            ),
            open = { opened += it },
        )

    private val shown get() = state.value.routeCheck.of(state.value.route)

    private fun checking(steps: suspend TestScope.() -> Unit) = scope.runTest { steps() }

    private fun TestScope.check() {
        checker.check()
        runCurrent()
    }

    @Test
    fun oneRequestIsUnderWayAtATimeAndItsResultIsKept() =
        checking {
            answer = CompletableDeferred()

            check()
            check()

            assertEquals(1, matched)
            assertEquals(CheckWork.Checking, shown.busy)

            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertNull(shown.busy)
            assertEquals(listOf(problem), shown.problems)
        }

    @Test
    fun offlineNothingIsAskedAndItIsSaid() =
        checking {
            online = false

            check()

            assertEquals(0, matched)
            assertEquals(CheckFailure.Offline, shown.failure)
            assertNull(shown.busy)
        }

    @Test
    fun aServiceThatDoesNotAnswerIsSaidAndCanBeAskedAgain() =
        checking {
            answer = CompletableDeferred(RoadAnswer(problem = RoadProblem.Unreachable))
            check()
            assertEquals(CheckFailure.Unreachable, shown.failure)

            answer = CompletableDeferred(RoadAnswer(byteArrayOf(1)))
            check()

            assertNull(shown.failure)
            assertEquals(2, matched)
        }

    @Test
    fun anAnswerTheCoreCannotReadIsSaid() =
        checking {
            broken = true

            check()

            assertEquals(CheckFailure.NotChecked, shown.failure)
            assertNull(shown.busy)
        }

    @Test
    fun whatWasFoundOnOneRouteIsNotShownOnAnother() =
        checking {
            answer = CompletableDeferred()
            check()

            state.update { it.copy(route = route.copy(id = "b")) }
            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertTrue(shown.problems.isEmpty())
            assertNull(shown.check)
        }

    @Test
    fun aProblemKeptAsDrawnStaysOffTheListWhenCheckedAgain() =
        checking {
            check()

            checker.keep(problem)
            check()

            assertTrue(shown.problems.isEmpty())
            assertEquals(2, matched)
        }

    @Test
    fun aFixOpensTheNewRouteUnderItsName() =
        checking {
            check()

            checker.fix(problem, "Test (fixed)")
            runCurrent()

            assertEquals(listOf("Test (fixed)"), opened.map { it.decodeToString() })
        }

    @Test
    fun aFixOpensWhenTheSameLoadIsShownAsACopyMeanwhile() =
        checking {
            val loaded = route.copy(load = 1uL)
            state.update { it.copy(route = loaded) }
            check()
            answer = CompletableDeferred()
            checker.fix(problem, "Test (fixed)")
            state.update { it.copy(route = loaded.copy(turns = 3)) }
            runCurrent()

            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertEquals(listOf("Test (fixed)"), opened.map { it.decodeToString() })
        }

    @Test
    fun aFixThatComesAfterTheDriverLeftIsDropped() =
        checking {
            check()
            answer = CompletableDeferred()
            checker.fix(problem, "Test (fixed)")
            runCurrent()

            state.update { it.copy(phase = Phase.Driving) }
            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertTrue(opened.isEmpty())
        }

    @Test
    fun aRouteFromTheRouterIsNotChecked() =
        checking {
            state.update { it.copy(route = route.copy(calculated = true)) }

            check()

            assertEquals(0, matched)
        }

    @Test
    fun stretchesThatTouchAreReplacedAsOneAndInTheOrderDriven() {
        val far = problem.copy(fromM = 900.0, toM = 950.0)
        val near = problem.copy(fromM = 230.0, toM = 300.0)

        val stretches = stretchesToFix(listOf(far, near, problem))

        assertEquals(listOf(100.0 to 300.0, 900.0 to 950.0), stretches.map { it.fromM to it.toM })
    }

    @Test
    fun oneTapReplacesNoMoreStretchesThanTheServiceShouldBeAskedFor() {
        val many = List(MAX_FIXES + 5) { problem.copy(fromM = it * 1_000.0, toM = it * 1_000.0 + 50.0) }

        assertEquals(MAX_FIXES, stretchesToFix(many).size)
    }
}
