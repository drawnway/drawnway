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
    private val asked = listOf(correction(0.0, "a"), correction(2.0, "b"), correction(4.0, "c"))

    private fun correction(
        fromM: Double,
        request: String,
        partial: String? = null,
    ) = RouteCorrection(fromM, fromM + 1.0, request, partial)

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
    fun withNoWayTheStretchIsAskedOnceMoreForLeavingWhatIsRefusedEarly() =
        runTest {
            val requests = mutableListOf<Pair<String, Long>>()
            val stretches = listOf(correction(0.0, "a", "a-part"), correction(2.0, "b", "b-part"))

            val turns =
                askInTurn(stretches, { true }) {
                    requests += it to currentTime
                    if (it == "a") RoadAnswer(problem = RoadProblem.NoWay) else RoadAnswer(it.encodeToByteArray())
                }

            assertEquals(listOf("a" to 0L, "a-part" to 1_000L, "b" to 2_000L), requests)
            assertEquals(listOf("a-part", "b"), (turns as Turns.All).answers.map { it.answer?.decodeToString() })
        }

    @Test
    fun whatWasNeverAskedAboutIsNotSaidToHaveNoWayAround() {
        val other = problem.copy(fromM = 500.0, toM = 600.0, road = "Rivoli")
        val versions =
            RouteVersions(
                "a",
                reversed = false,
                refused = listOf(spot),
                status = VersionStatus.Ready,
                asked = listOf(problem, other),
                notAsked = listOf(other),
                left = listOf(other),
            )

        assertEquals(listOf(problem), versions.avoided)
        assertTrue(versions.stillThere.isEmpty())
    }

    @Test
    fun aStreetLeftOnlyLaterIsGoneAroundInPart() {
        val other = problem.copy(fromM = 500.0, toM = 600.0, road = "Rivoli")
        val rest = problem.copy(toM = problem.fromM + 1.0)
        val new = problem.copy(road = "Tuileries")
        val versions =
            RouteVersions(
                "a",
                reversed = false,
                refused = listOf(spot),
                status = VersionStatus.Ready,
                asked = listOf(problem, other),
                left = listOf(rest, new),
            )

        assertEquals(listOf(other), versions.avoided)
        assertEquals(listOf(rest), versions.partly)
        assertEquals(listOf(new), versions.stillThere)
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
    fun whatTheTripMeetsIsNamedFirstAndThenTheNearest() {
        val way = listOf(Point(0.0, 0.0), Point(0.0, 0.01))
        val far = spot.copy(id = 2u, place = RefusedPlace.Spot(Point(0.001, 0.005)))
        val near = spot.copy(id = 3u, place = RefusedPlace.Spot(Point(0.0002, 0.005)))
        val met = spot.copy(id = 4u, place = RefusedPlace.Spot(Point(0.0012, 0.005)))
        val state = UiState(refused = listOf(far, met, near))

        assertEquals(listOf(4u, 3u, 2u), state.avoidedHere(way, entered = setOf(4u)).map { it.id })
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
        assertEquals(listOf(Entered(ProblemKind.REFUSED_SPOT, "Louvre", problem.refused)), kept.at(listOf(PLACE, PLACE)))
    }
}
