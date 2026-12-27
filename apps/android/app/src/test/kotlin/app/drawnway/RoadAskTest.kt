package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RoadChoice
import app.drawnway.core.StreetStretch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

// Public places of Paris.
private val START = Point(48.8606, 2.3376)
private val HALFWAY = Point(48.8656, 2.3212)
private val STREET = AvoidedStreet("Rue de Rivoli", listOf(START), emptyList())

class RoadAskTest {
    private val asked = mutableListOf<List<AvoidedStreet>>()

    @Test
    fun aClearRouteIsTakenAtOnceAndTheOthersAreLeftOut() =
        runTest {
            val clear = choice()
            val answer = ask(routes(choice(HALFWAY), clear)) as PlanAnswer.Routes

            assertEquals(listOf(clear), answer.choices)
            assertEquals(1, asked.size)
        }

    @Test
    fun aRouteStillAlongTheStreetIsAskedForAgainWithoutThatStretch() =
        runTest {
            val clear = choice()
            val answer = ask(routes(choice(HALFWAY)), routes(clear)) as PlanAnswer.Routes

            assertEquals(listOf(clear), answer.choices)
            assertEquals(listOf(HALFWAY), asked.last().single().missed)
            // The plan keeps what was learned.
            assertEquals(listOf(HALFWAY), answer.streets.single().missed)
        }

    @Test
    fun withNoOtherWayTheRouteIsGivenAndSaysSo() =
        runTest {
            val along = choice(HALFWAY)

            // The same stretch again: nothing new to ask.
            val same = ask(routes(along), routes(along)) as PlanAnswer.Routes
            assertEquals(listOf(along), same.choices)
            assertEquals(2, asked.size)

            asked.clear()
            // The stretches taken away left no road at all: the first answer stands.
            val none = ask(routes(along), PlanAnswer.Failed(Problem.NoRoadAround)) as PlanAnswer.Routes
            assertEquals(listOf(along), none.choices)
        }

    @Test
    fun itGivesUpAfterAFewRequests() =
        runTest {
            val answers = List(5) { routes(choice(Point(HALFWAY.lat, HALFWAY.lng + it))) }

            ask(*answers.toTypedArray())

            assertEquals(3, asked.size)
        }

    @Test
    fun aFailureIsPassedOn() =
        runTest {
            val failed = PlanAnswer.Failed(Problem.RoadService)

            assertSame(failed, ask(failed))
        }

    @Test
    fun whatIsAvoidedIsToBlameOnlyWhenThereIsAWayWithoutAvoidingIt() =
        runTest {
            val area = Entered(ProblemKind.REFUSED_AREA, "Area 1", 1u)

            val listed = whyNoWay({ routes(choice()) }, { routes(choice()) }, { area }) as PlanAnswer.Failed
            assertEquals(Problem.NoRoadAround, listed.problem)
            assertEquals(area, listed.blocked)

            val noRoad = PlanAnswer.Failed(Problem.NoRoad)
            val nowhere = whyNoWay({ noRoad }, { noRoad }, { area }) as PlanAnswer.Failed
            assertEquals(Problem.NoRoad, nowhere.problem)
            assertNull(nowhere.blocked)

            val unanswered = whyNoWay({ PlanAnswer.Failed(Problem.RoadService) }, { routes(choice()) }, { area }) as PlanAnswer.Failed
            assertEquals(Problem.RoadService, unanswered.problem)
            assertNull(unanswered.blocked)

            val cutOff = whyNoWay(null, { PlanAnswer.Failed(Problem.RoadService) }, { area }) as PlanAnswer.Failed
            assertEquals(Problem.RoadService, cutOff.problem)
        }

    @Test
    fun aPlaceOnAClosedStreetIsReachedByTheNearestOpenOneAndSaysSo() =
        runTest {
            val beside = choice()

            for (withoutAvoiding in listOf<(suspend () -> PlanAnswer)?>(null, { PlanAnswer.Failed(Problem.NoRoad) })) {
                val answer = whyNoWay(withoutAvoiding, { routes(beside) }, { null }) as PlanAnswer.Routes
                assertEquals(listOf(beside), answer.choices)
                assertEquals(Problem.NearestOpenRoad, answer.notice)
            }
        }

    @Test
    fun theNoticeOfARouteOutlivesTheStreetsKeptOff() =
        runTest {
            val told = routes(choice()).with(notice = Problem.NearestOpenRoad)

            assertEquals(Problem.NearestOpenRoad, (ask(told) as PlanAnswer.Routes).notice)
        }

    private suspend fun ask(vararg answers: PlanAnswer): PlanAnswer =
        offStreets(listOf(STREET), own = 1, request = { it.toString() }) { _, away ->
            asked += away
            answers[asked.size - 1]
        }

    private fun routes(vararg choices: RoadChoice) = PlanAnswer.Routes(choices.toList(), emptyList(), listOf(STREET))

    private fun choice(along: Point? = null) =
        RoadChoice(
            byteArrayOf(),
            listOf(START, HALFWAY),
            1_000.0,
            100.0,
            false,
            false,
            listOfNotNull(along?.let { StreetStretch(STREET.name, it) }),
        )
}
