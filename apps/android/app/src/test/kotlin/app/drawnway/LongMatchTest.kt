package app.drawnway

import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LongMatchTest {
    private val asked = mutableListOf<String>()

    private fun matching(silentAt: String? = null) =
        matchInPieces(
            match = { request ->
                asked += request
                if (request == silentAt) RoadAnswer(problem = RoadProblem.entries.first()) else RoadAnswer(request.toByteArray())
            },
            join = { answers -> answers.joinToString("+") { String(it) }.toByteArray() },
        )

    @Test
    fun theAnswersOfALongRouteAreJoinedInOrder() =
        runTest {
            assertEquals("a+b+c", matching()(listOf("a", "b", "c")).bytes?.let(::String))
        }

    @Test
    fun aRouteWithAPieceUnansweredIsNotTakenAsChecked() =
        runTest {
            val answer = matching(silentAt = "b")(listOf("a", "b", "c"))

            assertNull(answer.bytes)
            assertEquals(RoadProblem.entries.first(), answer.problem)
            assertEquals(listOf("a", "b"), asked)
        }
}
