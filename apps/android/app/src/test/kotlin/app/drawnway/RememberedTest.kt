package app.drawnway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RememberedTest {
    private var now = 1_000L
    private val kept = Remembered { now }
    private var asked = 0

    private suspend fun of(
        question: String,
        answer: String? = "yes",
    ) = kept
        .of(question) {
            asked++
            delay(100)
            answer?.toByteArray()
        }?.decodeToString()

    @Test
    fun theSameQuestionIsAskedOnceForAWhile() =
        runTest {
            assertEquals(listOf("yes", "yes"), listOf(async { of("a") }, async { of("a") }).awaitAll())
            assertEquals(1, asked)

            now += 10 * 60_000
            of("a")
            assertEquals(2, asked)
            // The clock was set back.
            now -= 60_000
            of("a")
            assertEquals(3, asked)
        }

    @Test
    fun aSlowQuestionHoldsUpNoOther() =
        runTest {
            val slow = async { kept.of("slow") { delay(60_000).let { null } } }
            runCurrent()
            assertEquals("yes", of("a"))
            assertEquals(100L, testScheduler.currentTime)
            slow.cancel()
        }

    @Test
    fun anAnswerForgottenIsAskedForAnew() =
        runTest {
            of("a")
            kept.forget("a")
            of("a")
            assertEquals(2, asked)
        }

    @Test
    fun aFailureIsNotKeptAndFewAnswersAre() =
        runTest {
            assertNull(of("a", answer = null))
            assertEquals("yes", of("a"))
            assertEquals(2, asked)

            repeat(16) { of("other $it") }
            of("a")
            assertEquals(19, asked)
        }
}
