package app.drawnway

import app.drawnway.core.FloodPlace
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.nav.RoadService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

private fun way(lng: Double) = RoadChoice(ByteArray(0), listOf(Point(0.0, 0.0), Point(0.0, lng)), 60.0, 100.0, false, false, emptyList())

class CrossingsTest {
    @Test
    fun countsBelongToTheRoutesTheyWereAskedFor() {
        val plan = RoadPlan(choices = listOf(way(1.0), way(2.0)))

        assertEquals(listOf(3, null), plan.counted(plan.choices, listOf(counted(1.0, 3), counted(2.0, null))).unlit)
        assertEquals(emptyList<Int?>(), plan.counted(listOf(way(1.0), way(2.0)), listOf(counted(1.0, 3), counted(2.0, 1))).unlit)
    }

    private fun counted(
        lng: Double,
        spots: Int?,
    ) = Counted(way(lng), emptyList(), spots?.let { count -> List(count) { Point(lng, it.toDouble()) } })

    /** The one with the fewest known, as the core picks with no limit to the detour. */
    private val fewest: suspend (List<Counted>) -> Int? = { routes ->
        routes
            .withIndex()
            .filter { it.value.spots != null }
            .minByOrNull {
                it.value.spots
                    .orEmpty()
                    .size
            }?.index
    }

    @Test
    fun theWayIsAskedForAgainAroundEverythingMetUntilNoneIsLeft() =
        runTest {
            val first = listOf(counted(1.0, 2), counted(2.0, 4))
            val answers = ArrayDeque(listOf(counted(3.0, 1), counted(4.0, 0)))
            val asked = mutableListOf<Int>()

            val found =
                fewerCrossings(first, bestOf = fewest) { spots ->
                    asked += spots.size
                    listOf(answers.removeFirst())
                }

            assertEquals(listOf(2, 3), asked)
            assertEquals(
                listOf(4.0, 1.0, 2.0),
                found.map {
                    it.choice.line
                        .last()
                        .lng
                },
            )
        }

    @Test
    fun withNoWayAroundTheRoutesStayAsTheyWere() =
        runTest {
            val first = listOf(counted(2.0, 4), counted(1.0, 2))
            var asked = 0

            val found =
                fewerCrossings(first, bestOf = fewest) {
                    asked++
                    emptyList()
                }

            assertEquals(1, asked)
            assertEquals(
                listOf(1.0, 2.0),
                found.map {
                    it.choice.line
                        .last()
                        .lng
                },
            )
        }

    @Test
    fun theRouteTheDriverPickedStaysPickedWhenABetterOneGoesFirst() {
        val routes = listOf(counted(1.0, 2), counted(2.0, 4))
        val plan = RoadPlan(choices = routes.map { it.choice }, selected = 1)
        val better = counted(3.0, 0)

        val next = plan.withRoutes(listOf(better) + routes)
        assertEquals(2, next.selected)
        assertEquals(listOf(0, 2, 4), next.unlit)
        // One nobody picked gives its place to the better one.
        assertEquals(0, plan.copy(selected = 0).withRoutes(listOf(better) + routes).selected)
    }

    @Test
    fun theDriestGoesFirstAndStaysThereWhenTheWeatherDoesNotAnswerAgain() {
        val (wet, dry) = listOf(counted(1.0, 0), counted(2.0, 4))
        val place = FloodPlace(emptyList(), false, 0u, listOf(Point(0.0, 0.0)))
        val plan = RoadPlan(choices = listOf(dry.choice, wet.choice), floods = listOf(place))
        val byComfort = listOf(wet, dry)

        assertEquals(listOf(dry, wet), byComfort.withDriestFirst(plan, driest = null))
        assertEquals(listOf(dry, wet), byComfort.withDriestFirst(RoadPlan(), Driest(dry.choice, emptyList())))
        assertEquals(byComfort, byComfort.withDriestFirst(plan, Driest(wet.choice, emptyList())))
        // With nothing known to flood, comfort alone decides.
        assertEquals(byComfort, byComfort.withDriestFirst(plan.copy(floods = emptyList()), driest = null))
    }

    @Test
    fun aPickedRouteThatFloodsMoreIsStillKnownToWhenItIsNotAmongTheBetterOnes() {
        val (picked, other, better) = listOf(way(1.0), way(2.0), way(3.0))
        val plan = RoadPlan(choices = listOf(other, picked), wetter = listOf(picked)).picking(1)

        val among = listOf(better, other)
        assertEquals(listOf(picked, other), plan.wetterWith(Driest(better, emptyList(), wetter = listOf(other), among = among)))
        // Looked at again, it no longer floods more.
        assertEquals(emptyList<RoadChoice>(), plan.wetterWith(Driest(better, emptyList(), among = among + picked)))
        assertEquals(listOf(picked), plan.wetterWith(null))
    }

    @Test
    fun theFirstRouteStaysPickedOnceTheDriverTappedIt() {
        val routes = listOf(counted(1.0, 2), counted(2.0, 4))
        val plan = RoadPlan(choices = routes.map { it.choice }).picking(0)

        assertEquals(1, plan.withRoutes(listOf(counted(3.0, 0)) + routes).selected)
    }

    @Test
    fun theLanesStayWithTheirRoutesWhenTheOrderChanges() {
        val narrow = Counted(way(1.0), emptyList(), null, lanes = 1.0)
        val wide = Counted(way(2.0), emptyList(), null, lanes = 3.0)
        val plan = RoadPlan(choices = listOf(narrow.choice, wide.choice)).picking(0)

        val next = plan.withRoutes(listOf(wide, narrow))
        assertEquals(listOf(3.0, 1.0), next.lanes)
        assertEquals(narrow.choice, next.chosen)
    }

    @Test
    fun theRouteTheDriverPickedIsNotPushedOutOfTheList() {
        val routes = listOf(counted(1.0, 2), counted(2.0, 4), counted(3.0, 6))
        val plan = RoadPlan(choices = routes.map { it.choice }, selected = 2, unlit = listOf(2, 4, 6))

        val next = plan.withRoutes(listOf(counted(4.0, 0)) + routes.take(2))
        assertEquals(routes[2].choice, next.chosen)
        assertEquals(6, next.unlit.last())
    }

    private val keepAll: suspend (List<Counted>, Int) -> List<Counted> = { routes, _ -> routes }

    @Test
    fun aWayLeftOutIsAskedBesideInTheNextQuestion() =
        runTest {
            val asked = mutableListOf<Int>()
            val first = listOf(counted(1.0, 0))

            // Every answer runs along a street to avoid, so none can be offered.
            val found =
                waysBeside(first, first, keepAll) { _, files ->
                    asked += files.size
                    OtherWays(emptyList(), emptyList(), met = listOf(byteArrayOf(files.size.toByte())))
                }

            assertEquals(listOf(1, 2, 3, 4, 5), asked)
            assertEquals(first, found)
        }

    @Test
    fun noMoreIsAskedOnceThereAreEnoughWays() =
        runTest {
            var asked = 0
            val first = listOf(counted(1.0, 0))

            val found =
                waysBeside(first, first, keepAll) { round, _ ->
                    asked++
                    val ways = List(3) { way(round * 3.0 + it).copy(gpx = byteArrayOf(round.toByte(), it.toByte())) }
                    OtherWays(ways, emptyList(), met = ways.map { it.gpx })
                }

            assertEquals(2, asked)
            assertEquals(7, found.size)
        }

    @Test
    fun aServiceThatDoesNotAnswerChangesNothing() =
        runTest {
            val first = listOf(counted(1.0, 0), counted(2.0, 1))

            var asked = 0

            assertEquals(
                first,
                waysBeside(first, first, keepAll) { _, _ ->
                    asked++
                    null
                },
            )
            assertEquals(2, asked)
        }

    @Test
    fun aWayAlreadyMetEndsTheQuestions() =
        runTest {
            var asked = 0
            val first = listOf(counted(1.0, 0))

            waysBeside(first, first, keepAll) { _, _ ->
                asked++
                OtherWays(emptyList(), emptyList(), met = listOf(byteArrayOf(7)))
            }

            assertEquals(2, asked)
        }

    @Test
    fun aSearchThatIsStoppedIsNoLongerSaidToBeGoingOn() =
        runTest {
            val state = MutableStateFlow(UiState(plan = RoadPlan(choices = listOf(way(1.0)), improving = true)))

            val idle =
                RoadService(
                    searchUrl = "https://search.invalid/api/",
                    routeUrl = "https://route.invalid/route",
                    pointsUrls = emptyList(),
                    agent = "Drawnway/test",
                    io = Dispatchers.Unconfined,
                    clock = { 0L },
                )

            CrossingCounts(state, this, idle).stop()

            assertEquals(false, state.value.plan.improving)
        }

    @Test
    fun everyWayAddedIsLookedAtAndTheOnesOfferedBeforeAreNot() =
        runTest {
            val (offered, added, refused) = List(3) { counted(1.0 + it, 0) }
            val looked = mutableListOf<RoadChoice>()

            val kept =
                keptClear(listOf(refused, offered, added), listOf(offered.choice)) { ways ->
                    looked += ways
                    ways.filter { it === added.choice }
                }

            assertEquals(listOf(offered, added), kept)
            assertEquals(listOf(refused.choice, added.choice), looked)
        }
}
