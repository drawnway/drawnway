package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RouteCorrection
import app.drawnway.core.RouteProblem
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// A public place of Paris.
private val PLACE = Point(48.8606, 2.3376)

@OptIn(ExperimentalCoroutinesApi::class)
class RouteVersionsTest {
    private val asked = listOf(RouteCorrection(0.0, 1.0, "a"), RouteCorrection(2.0, 3.0, "b"), RouteCorrection(4.0, 5.0, "c"))
    private val spot = RefusedEntry(1u, "Louvre", enabled = true, place = RefusedPlace.Spot(PLACE))
    private val problem = RouteProblem(ProblemKind.REFUSED_SPOT, 1.0, 2.0, PLACE, "Louvre", emptyList(), 1u)

    @Test
    fun theCorrectionsAreAskedASecondApartAndNoWayIsAnAnswer() =
        runTest {
            val times = mutableListOf<Long>()

            val turns =
                askInTurn(asked, { true }) {
                    times += currentTime
                    if (it == "b") RoadAnswer(problem = RoadProblem.NoWay) else RoadAnswer(byteArrayOf(1))
                }

            assertEquals(listOf(0L, 1_000L, 2_000L), times)
            assertEquals(listOf(true, false, true), (turns as Turns.All).answers.map { it.answer != null })
        }

    @Test
    fun anotherErrorEndsTheCorrectionsAndIsNotNoWay() =
        runTest {
            var requests = 0

            val turns =
                askInTurn(asked, { true }) {
                    requests++
                    RoadAnswer(problem = RoadProblem.Nothing)
                }

            assertEquals(RoadProblem.Nothing, (turns as Turns.Failed).problem)
            assertEquals(1, requests)
        }

    @Test
    fun anAnswerNobodyWaitsForIsDroppedAndNoMoreIsAsked() =
        runTest {
            var wanted = true
            var requests = 0

            val turns =
                askInTurn(asked, { wanted }) {
                    requests++
                    wanted = false
                    RoadAnswer(byteArrayOf(1))
                }

            assertEquals(Turns.Dropped, turns)
            assertEquals(1, requests)
        }

    @Test
    fun aKeptAnswerHoldsUntilTheListOrTheRouteChanges() {
        val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = listOf(PLACE), id = "a")
        val mark = answerMark(route, listOf(spot))
        val kept = checkNotNull(KeptAsDrawn.decode(KeptAsDrawn.adding(null, mark, listOf(problem)).encode()))

        assertTrue(kept.unanswered(listOf(problem), mark).isEmpty())
        val other = problem.copy(fromM = 50.0, toM = 60.0)
        assertEquals(listOf(other), kept.unanswered(listOf(problem, other), mark))
        assertEquals(listOf(problem), kept.unanswered(listOf(problem), answerMark(route, emptyList())))
        assertEquals(listOf(problem), kept.unanswered(listOf(problem), answerMark(route.copy(lengthMeters = 950.0), listOf(spot))))
    }

    @Test
    fun aLiftedEntryIsNotInForceAndTheListKeepsIt() {
        val state = UiState(refused = listOf(spot), lifted = setOf(1u))

        assertTrue(state.refusedNow().isEmpty())
        assertEquals(listOf(spot), state.refused)
        assertEquals(listOf(spot), state.avoidedHere(emptyList(), emptySet()))
    }

    @Test
    fun whatWasLiftedEndsWithTheTrip() {
        val preview = TripSubject(driving = false, nothing = false, drawnRoute = "a")
        val driving = preview.copy(driving = true)

        assertFalse(tripEnded(preview, driving))
        assertTrue(tripEnded(driving, preview))
        assertTrue(tripEnded(preview, preview.copy(drawnRoute = "b")))
        assertTrue(tripEnded(preview, preview.copy(nothing = true, drawnRoute = null)))
        // A calculated route asked for again is the same trip.
        assertFalse(tripEnded(preview.copy(drawnRoute = null), preview.copy(drawnRoute = null)))
    }

    @Test
    fun aRefusedPlaceIsNamedAsTheListNamesIt() {
        val kept = OffRefused({ listOf(spot) }, keep = { body, _ -> "$body off" }, find = { _, _ -> listOf(problem) })

        assertEquals("body off", kept.off("body"))
        assertEquals(listOf(Entered(ProblemKind.REFUSED_SPOT, "Louvre")), kept.at(listOf(PLACE, PLACE)))
    }
}
