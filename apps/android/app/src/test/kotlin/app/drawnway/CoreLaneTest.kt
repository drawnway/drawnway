package app.drawnway

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class CoreLaneTest {
    /** Runs what it was given only when told to. */
    private class Held : CoroutineDispatcher() {
        private val waiting = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            waiting.add(block)
        }

        fun run() {
            while (waiting.isNotEmpty()) waiting.removeFirst().run()
        }
    }

    private val scope = TestScope(StandardTestDispatcher())
    private val thread = StandardTestDispatcher(scope.testScheduler)
    private val compute = Held()
    private val done = mutableListOf<String>()
    private val lane = CoreLane(thread, compute) { "core" }

    @Test
    fun theCoreThreadStaysFreeAndCallsRunInTheOrderAsked() =
        scope.runTest {
            launch { lane.call { done += "first" } }
            launch { lane.call { done += "second" } }
            launch(thread) { done += "fix" }
            runCurrent()
            assertEquals(listOf("fix"), done)

            compute.run()
            runCurrent()

            assertEquals(listOf("fix", "first", "second"), done)
        }

    @Test
    fun aCallerCancelledMeanwhileDoesNotGetTheAnswer() =
        scope.runTest {
            val asked = launch { done += lane.call { "answer" }.orEmpty() }
            runCurrent()

            asked.cancel()
            compute.run()
            runCurrent()

            assertEquals(emptyList<String>(), done)
        }
}
