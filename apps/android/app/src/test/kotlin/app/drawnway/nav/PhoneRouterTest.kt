package app.drawnway.nav

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneRouterTest {
    private var roads: File? = File("sp.tar")
    private var says = """{"trip":{}}"""
    private var opened = 0
    private var closed = 0
    private var broken = false

    private inner class Engine : RoadEngine {
        override fun route(request: String) = says

        override fun match(request: String) = says

        override fun times(request: String) = says

        override fun close() {
            closed++
        }
    }

    private fun TestScope.router() =
        PhoneRouter(
            roadsFor = { roads },
            open = {
                if (broken) throw IOException("not a file of roads")
                opened++
                Engine()
            },
            scope = this,
            io = StandardTestDispatcher(testScheduler),
            report = {},
        )

    @Test
    fun aRouteInsideAKeptRegionIsAnsweredHere() =
        runTest {
            assertEquals(says, router().route("{}", bestOrder = false)?.bytes?.decodeToString())
        }

    @Test
    fun outsideTheKeptRegionsNothingIsOpened() =
        runTest {
            roads = null
            assertNull(router().route("{}", bestOrder = false))
            assertEquals(0, opened)
        }

    @Test
    fun whatTheEngineRefusesIsAProblemAndNotARoute() =
        runTest {
            says = """{"code":442,"message":"No path could be found for input"}"""
            val answer = router().match("{}")
            assertNull(answer?.bytes)
            assertEquals(RoadProblem.NoWay, answer?.problem)
        }

    @Test
    fun theWordsOfTheLibraryAreReadToo() {
        assertEquals(RoadProblem.NoRoad, answerOf("ValhallaError(code=171, No suitable edges near location)").problem)
        assertEquals(RoadProblem.TooFar, answerOf("ValhallaError(code=154, Path distance exceeds the max distance limit)").problem)
    }

    @Test
    fun anEngineThatDoesNotOpenLeavesItToTheServer() =
        runTest {
            broken = true
            assertNull(router().route("{}", bestOrder = false))
        }

    @Test
    fun theEngineStaysOpenBetweenAnswersAndIsClosedWhenIdle() =
        runTest {
            val router = router()
            router.route("{}", bestOrder = false)
            router.match("{}")
            assertEquals(1, opened)
            assertEquals(0, closed)
            advanceUntilIdle()
            assertEquals(1, closed)
        }

    @Test
    fun theEngineIsLetGoWhenTheTripServiceEnds() =
        runTest {
            val router = router()
            router.route("{}", bestOrder = false)
            router.release()
            runCurrent()
            assertEquals(1, closed)
        }
}
