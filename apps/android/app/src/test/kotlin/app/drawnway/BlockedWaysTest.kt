package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RoadChoice
import app.drawnway.core.StreetStretch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Public places of Paris.
private val START = Point(48.8606, 2.3376)
private val END = Point(48.8656, 2.3212)

@OptIn(ExperimentalCoroutinesApi::class)
class BlockedWaysTest {
    private val clear = choice(900.0)
    private val quick = BlockedWay(choice(600.0), listOf(entered(1u)))
    private val both = BlockedWay(choice(500.0), listOf(entered(1u), entered(2u)))

    @Test
    fun onlyWaysThroughTheListOfTheDriverAreOffered() {
        val closed = BlockedWay(choice(400.0), listOf(entered(1u), entered(99u)))
        val free = BlockedWay(choice(700.0), emptyList())
        val same = BlockedWay(choice(900.0), listOf(entered(1u)))

        val found = listOf(quick, closed, free, both, same)
        assertEquals(listOf(both, quick), found.toOffer(listOf(clear), setOf(1u, 2u), RouteChoice.Fastest))
        // The service put the most comfortable first, which need not be the quickest.
        assertEquals(listOf(quick, both), found.toOffer(listOf(clear), setOf(1u, 2u), RouteChoice.Comfortable))
    }

    @Test
    fun aWayLetThroughIsSelectedAndTheOthersWaitForTheirOwnYes() {
        val plan = RoadPlan(choices = listOf(clear), unlit = listOf(3), blocked = listOf(both, quick))

        val opened = plan.unblocked(1, setOf(1u))
        assertEquals(listOf(quick.choice, clear), opened.choices)
        assertEquals(quick.choice, opened.chosen)
        assertEquals(listOf(null, 3), opened.unlit)
        assertEquals(listOf(both), opened.blocked)
        // The ways found afterwards join the list and do not take its place.
        assertTrue(opened.byDriver)

        // The one picked goes first, and what it let through opens the other as well.
        val all = plan.unblocked(0, setOf(1u, 2u))
        assertEquals(listOf(both.choice, quick.choice, clear), all.choices)
        assertTrue(all.blocked.isEmpty())
        assertEquals(plan, plan.unblocked(5, emptySet()))
    }

    @Test
    fun aBlockedWayIsLookedAtOnTheMapWithNothingLetThrough() {
        val plan = RoadPlan(choices = listOf(clear), blocked = listOf(both, quick), choosing = true)
        val state = UiState(plan = plan.copy(looked = 1))

        assertEquals(quick, state.plan.lookedAt)
        assertEquals(quick.choice.line, state.shownLine())
        assertEquals(listOf(clear.line), state.plan.otherLines())
        assertEquals(listOf(both.choice.line), state.plan.blockedLines())
        // Still blocked, and the route selected is the one there was.
        assertEquals(listOf(both, quick), state.plan.blocked)
        assertEquals(clear, state.plan.chosen)
        assertTrue(state.lifted.isEmpty())

        assertNull(state.plan.picking(0).lookedAt)
        assertNull(state.plan.unblocked(1, setOf(1u)).lookedAt)
        assertNull(state.plan.copy(choosing = false).lookedAt)
    }

    @Test
    fun theWayLookedAtIsMarkedWhereItGoesThroughWhatIsAvoided() {
        val way =
            choice(600.0).copy(
                stillAlong =
                    listOf(
                        StreetStretch("Rue de Rivoli", START, line = listOf(START, END)),
                        StreetStretch("Rue Royale", END, line = listOf(END, START)),
                    ),
            )
        val parts = way.partsOn(listOf(AvoidedStreet("Rue de Rivoli", listOf(START), emptyList())))
        assertEquals(listOf(listOf(START, END)), parts.map { it.stretch })

        val plan = RoadPlan(choices = listOf(clear), blocked = listOf(BlockedWay(way, listOf(entered(1u)), parts)), choosing = true)
        assertTrue(UiState(plan = plan).problemsOnMap().isEmpty())
        assertEquals(parts, UiState(plan = plan.copy(looked = 0)).problemsOnMap())
    }

    @Test
    fun aYesOpensNoRouteWhileABlockedWayIsOnTheMap() {
        val open = choice(700.0)
        val plan = RoadPlan(choices = listOf(open), blocked = listOf(quick), choosing = true)
        assertEquals(open, plan.toOpen)
        assertEquals(null, plan.copy(looked = 0).toOpen)
    }

    @Test
    fun withNoOtherWayTheFirstBlockedOneIsOnTheMap() {
        val plan = RoadPlan(blocked = listOf(both, quick), choosing = true)
        assertEquals(both, plan.lookedAt)
        assertEquals(quick, plan.copy(looked = 1).lookedAt)
    }

    @Test
    fun whatItSavesIsToldAgainstTheQuickestRouteOffered() {
        val plan = RoadPlan(choices = listOf(choice(1_200.0), clear))
        assertEquals(300.0, plan.savedBy(quick))
        assertNull(plan.savedBy(BlockedWay(choice(890.0), listOf(entered(1u)))))
        assertNull(RoadPlan().savedBy(quick))
    }

    @Test
    fun aWholeStreetIsKnownByTheNameTheRouteRunsAlong() {
        val street = RefusedPlace.Street(points = listOf(START), stretch = null, oneWay = false)
        val list = listOf(RefusedEntry(1u, "Rue de Rivoli", true, street), RefusedEntry(2u, "Rue Royale", true, street))
        val near = list.wholeStreets()
        val along = choice(600.0, "Rue de Rivoli")

        assertEquals(listOf(Entered(ProblemKind.REFUSED_STREET, "Rue de Rivoli", 1u)), list.along(along, near))
        assertEquals(emptyList<Entered>(), list.along(along, emptyList<AvoidedStreet>()))
    }

    @Test
    fun theyAreKeptWhenTheRoutesAreOrderedAgainMeanwhile() =
        runTest {
            val answer = CompletableDeferred<List<BlockedWay>>()
            val plan = RoadPlan(choices = listOf(clear), choosing = true)
            val list = listOf(RefusedEntry(1u, "Spot", true, RefusedPlace.Spot(START)))
            val state = MutableStateFlow(UiState(plan = plan, refused = list))
            var done = 0
            AvoidCosts(state, backgroundScope) { answer.await() }.ask(plan) { done++ }
            runCurrent()
            assertEquals(0, done)

            state.value = state.value.copy(plan = plan.copy(choices = listOf(choice(950.0), clear)))
            answer.complete(listOf(quick))
            runCurrent()

            assertEquals(listOf(quick), state.value.plan.blocked)
            assertEquals(1, done)
        }

    @Test
    fun withNoWayAroundTheListTheWaysThroughItAreShownAlone() =
        runTest {
            val list = listOf(RefusedEntry(1u, "Spot", true, RefusedPlace.Spot(START)))
            val state = MutableStateFlow(UiState(refused = list))
            AvoidCosts(state, backgroundScope) { listOf(quick) }.offerOnlyThrough(RoadPlan(destination = PlacePin(END, null)))

            assertTrue(state.value.plan.choosing)
            assertNull(state.value.plan.chosen)
            assertEquals(listOf(quick), state.value.plan.blocked)
        }

    @Test
    fun theWaysThroughTheListDoNotCoverWhatTheDriverWentOnTo() =
        runTest {
            val list = listOf(RefusedEntry(1u, "Spot", true, RefusedPlace.Spot(START)))
            val other = RoadPlan(destination = PlacePin(START, null))
            for (moved in listOf<
                (
                    UiState,
                ) -> UiState,
            >({ it.copy(plan = other) }, { it.copy(phase = Phase.Loading) }, { it.copy(findingRoad = true) })) {
                val answer = CompletableDeferred<List<BlockedWay>>()
                val state = MutableStateFlow(UiState(refused = list))
                val costs = AvoidCosts(state, backgroundScope) { answer.await() }
                val asking = launch { costs.offerOnlyThrough(RoadPlan(destination = PlacePin(END, null))) }
                runCurrent()
                val now = moved(state.value)
                state.value = now
                answer.complete(listOf(quick))
                asking.join()
                assertEquals(now, state.value)
            }
        }

    private fun entered(id: UInt) = Entered(ProblemKind.REFUSED_AREA, "Place $id", id)

    private fun choice(
        timeS: Double,
        along: String? = null,
    ) = RoadChoice(
        byteArrayOf(),
        listOf(START, END),
        timeS,
        5_000.0,
        hasToll = false,
        hasHighway = false,
        stillAlong = listOfNotNull(along?.let { StreetStretch(it, START) }),
    )
}
