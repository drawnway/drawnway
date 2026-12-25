package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RoadMarks
import app.drawnway.core.RoadTile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val DAY_MS = 24L * 60 * 60 * 1000

@OptIn(ExperimentalCoroutinesApi::class)
class RoadsideTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())
    private val now = 400 * DAY_MS
    private val asked = mutableListOf<String>()
    private var answer: ByteArray? = "one camera".toByteArray()
    private val allowed = Preferences(onlineLookups = true)
    private val state = MutableStateFlow(UiState(route = route("a"), saved = listOf(saved("a")), preferences = allowed))

    private fun route(id: String) = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList(), id = id)

    private fun saved(id: String) = SavedRoute(id, name = null, lengthMeters = 900.0, turns = 2, addedAtMillis = 0)

    private fun kept(id: String) = File(disk.root, "$id.json")

    private val fetched = mutableListOf<RoadTile>()

    /** What the core asks of the road under the vehicle, what the device answers, and what the core was handed. */
    private val roadQuestions = mutableListOf<String>()
    private val matched = mutableMapOf<String, ByteArray>()
    private val roadAnswers = mutableListOf<String>()

    /** What happens while the core reads the files of a route. */
    private var whileReading: () -> Unit = {}

    /** An answer the core refuses. Null when it takes them all. */
    private var refused: String? = null

    /** What happens once the core refused an answer. */
    private var afterRefusal: () -> Unit = {}

    /** The loading the core holds. An answer for another one is not taken. */
    private var coreLoad = route("a").load

    /** What the published files hold for the one tile of the route. Null when they cannot be had. */
    private var file: ByteArray? = null

    /** What the rest that is asked about a route says at each turn: whether it had its answer. */
    private val settledAt = mutableListOf<Boolean>()

    /** A core that reads an answer, or a file, as one camera for each of its bytes. */
    private val roadside by lazy {
        Roadside(
            state,
            scope,
            StandardTestDispatcher(scope.testScheduler),
            RoadsideSources(
                file = { tile ->
                    fetched += tile
                    file
                },
                ask = { query ->
                    asked += query
                    answer
                },
                match = { request -> matched[request] },
            ),
            RoadsideCore(
                tiles = { listOf(RoadTile(47u, 72u)) },
                takeTiles = { _, files -> marks(files.sumOf { it.size }).also { whileReading() } },
                query = { load -> "query".takeIf { load == coreLoad } },
                take = { load, bytes ->
                    when {
                        load != coreLoad -> AnswerTaken.OtherRoute
                        bytes.decodeToString() == refused -> AnswerTaken.Refused.also { afterRefusal() }
                        else -> AnswerTaken.Taken(marks(bytes.size))
                    }
                },
                roadHere = { roadQuestions.removeFirstOrNull() },
                takeRoadHere = { roadAnswers += it.decodeToString() },
            ),
            folder = disk.root,
            wallClock = { now },
            afterPoints = { settledAt.isEmpty() || settledAt.removeFirst() },
        )
    }

    private fun marks(cameras: Int) =
        RoadMarks(
            cameras = List(cameras) { Point(0.0, 0.0) },
            redLights = emptyList(),
            zones = emptyList(),
            signals = emptyList(),
        )

    /** What a route has after it was asked about once. What had no answer is asked again only later. */
    private fun refreshed(): RoadMarks? {
        roadside.refresh()
        scope.runCurrent()
        return state.value.roadMarks
    }

    @Test
    fun theRoadUnderTheVehicleIsAskedOfTheDeviceOnly() =
        scope.runTest {
            state.value = UiState(freeDrive = true, preferences = Preferences(onlineLookups = false))
            roadQuestions += listOf("in a region", "outside")
            matched["in a region"] = "50".toByteArray()
            repeat(3) {
                roadside.follow()
                advanceUntilIdle()
            }
            // With no answer the core is told so, and shows no limit of a road left behind.
            assertEquals(listOf("50", ""), roadAnswers)
            assertTrue(asked.isEmpty())
        }

    @Test
    fun aLateAnswerForAnEarlierRouteIsNotPutOnTheCurrentOne() =
        scope.runTest {
            file = "xx".toByteArray()
            // The same route driven backwards: its name stays, and it is loaded again.
            whileReading = { state.value = state.value.copy(route = route("a").copy(load = coreLoad + 1uL)) }

            assertNull(refreshed())
        }

    @Test
    fun aRouteIsAskedAboutOnceAndTheAnswerIsKeptWithIt() =
        scope.runTest {
            assertEquals(10, refreshed()?.cameras?.size)
            assertEquals("one camera", kept("a").readText())

            answer = null
            assertEquals(10, refreshed()?.cameras?.size)
            assertEquals(listOf("query"), asked)
        }

    @Test
    fun withoutConsentNothingIsAskedAndWhatIsOnTheDeviceIsShown() =
        scope.runTest {
            state.value = state.value.copy(preferences = Preferences())
            assertNull(refreshed())

            kept("a").writeText("old")
            assertEquals(3, refreshed()?.cameras?.size)

            assertTrue(asked.isEmpty())
            assertTrue(fetched.isEmpty())
        }

    @Test
    fun anOldAnswerIsAskedForAgainAndStaysInUseWhenTheServiceIsAway() =
        scope.runTest {
            kept("a").writeText("old")
            kept("a").setLastModified(now - 31 * DAY_MS)

            answer = null
            assertEquals(3, refreshed()?.cameras?.size)
            assertEquals("old", kept("a").readText())

            answer = "newer".toByteArray()
            assertEquals(5, refreshed()?.cameras?.size)
            assertEquals("newer", kept("a").readText())
            assertEquals(2, asked.size)
        }

    @Test
    fun aKeptAnswerTheCoreRefusesIsDroppedAndTheServiceAskedOnce() =
        scope.runTest {
            kept("a").writeText("partial")
            kept("a").setLastModified(now - DAY_MS)
            refused = "partial"
            answer = null

            assertNull(refreshed())

            assertEquals(1, asked.size)
            assertFalse(kept("a").exists())
        }

    @Test
    fun aRefusedKeptAnswerIsReplacedByWhatTheServiceSaysNow() =
        scope.runTest {
            kept("a").writeText("partial")
            kept("a").setLastModified(now - DAY_MS)
            refused = "partial"
            answer = "newer".toByteArray()

            assertEquals(5, refreshed()?.cameras?.size)

            assertEquals(1, asked.size)
            assertEquals("newer", kept("a").readText())
        }

    @Test
    fun anAnswerOfTheServiceTheCoreRefusesIsNotAskedForAgainOrKept() =
        scope.runTest {
            refused = "one camera"

            assertNull(refreshed())

            assertEquals(1, asked.size)
            assertFalse(kept("a").exists())
        }

    @Test
    fun aKeptAnswerStaysWhenTheCoreHoldsAnotherRouteBeforeTheScreenShowsIt() =
        scope.runTest {
            kept("a").writeText("good")
            kept("a").setLastModified(now - DAY_MS)
            coreLoad += 1uL

            assertNull(refreshed())

            assertTrue(asked.isEmpty())
            assertEquals("good", kept("a").readText())
        }

    @Test
    fun aKeptAnswerStaysWhenTheRouteChangesWhileItIsRead() =
        scope.runTest {
            kept("a").writeText("good")
            kept("a").setLastModified(now - DAY_MS)

            roadside.refresh()
            coreLoad += 1uL
            state.value = state.value.copy(route = route("b").copy(load = coreLoad))
            scope.advanceUntilIdle()

            assertNull(state.value.roadMarks)
            assertTrue(asked.isEmpty())
            assertEquals("good", kept("a").readText())
        }

    @Test
    fun aRouteOpenedWhileAKeptAnswerIsRefusedIsNotToldToTheService() =
        scope.runTest {
            kept("a").writeText("bad")
            kept("a").setLastModified(now - DAY_MS)
            refused = "bad"
            afterRefusal = { coreLoad += 1uL }

            assertNull(refreshed())

            assertTrue(asked.isEmpty())
        }

    @Test
    fun withTheMarksTurnedOffNothingIsAskedAndNothingIsDrawn() =
        scope.runTest {
            refreshed()
            state.value = state.value.copy(preferences = state.value.preferences.copy(roadMarks = false))

            assertNull(refreshed())
            assertEquals(1, asked.size)
        }

    @Test
    fun whatWasKeptForARouteGoneFromTheLibraryIsDropped() =
        scope.runTest {
            kept("gone").writeText("left behind")

            refreshed()

            assertFalse(kept("gone").exists())
            assertTrue(kept("a").exists())
        }

    @Test
    fun theMarksOfARouteClosedMeanwhileAreNotDrawnOnTheNextOne() =
        scope.runTest {
            roadside.refresh()
            state.value = state.value.copy(route = route("b"))
            scope.advanceUntilIdle()

            assertNull(state.value.roadMarks)
        }

    @Test
    fun thePublishedFilesAreReadFirstAndNoMapServiceIsToldOfTheRoute() =
        scope.runTest {
            file = "four".toByteArray()
            assertEquals(4, refreshed()?.cameras?.size)
            assertTrue(asked.isEmpty())

            // Kept on the device: the next route through there fetches nothing.
            file = null
            assertEquals(4, refreshed()?.cameras?.size)
            assertEquals(1, fetched.size)
        }

    @Test
    fun anOldFileIsFetchedAgainAndStaysInUseWhenItCannotBe() =
        scope.runTest {
            val kept = File(File(disk.root, "tiles"), "47-72.csv")
            kept.parentFile?.mkdirs()
            kept.writeText("old")
            kept.setLastModified(now - 8 * DAY_MS)

            assertEquals(3, refreshed()?.cameras?.size)
            assertEquals(1, fetched.size)
            assertTrue(asked.isEmpty())

            file = "newer".toByteArray()
            assertEquals(5, refreshed()?.cameras?.size)
            assertEquals("newer", kept.readText())
        }

    @Test
    fun aFileTheOpenRouteReadsIsNotDroppedHoweverOldAndAnotherOneIs() =
        scope.runTest {
            val tiles = File(disk.root, "tiles").apply { mkdirs() }
            val read = File(tiles, "47-72.csv").apply { writeText("old") }
            val other = File(tiles, "1-1.csv").apply { writeText("x") }
            read.setLastModified(now - 100 * DAY_MS)
            other.setLastModified(now - 100 * DAY_MS)

            // No network for a long time: the old file is all there is.
            assertEquals(3, refreshed()?.cameras?.size)

            assertTrue(read.exists())
            assertFalse(other.exists())
        }

    @Test
    fun marksTheServiceGaveNoAnswerAboutComeOnceItIsBack() =
        scope.runTest {
            answer = null
            roadside.refresh()
            runCurrent()
            assertNull(state.value.roadMarks)

            answer = "back".toByteArray()
            advanceUntilIdle()
            assertEquals(
                4,
                state.value.roadMarks
                    ?.cameras
                    ?.size,
            )
            assertEquals(2, asked.size)
        }

    @Test
    fun theRestIsAskedAgainWithoutAskingForTheMarksOnceMore() =
        scope.runTest {
            settledAt += listOf(false, false, true)

            assertEquals(answer?.size, refreshed()?.cameras?.size)
            advanceUntilIdle()

            assertTrue(settledAt.isEmpty())
            assertEquals(1, asked.size)
        }

    @Test
    fun aServiceThatStaysAwayIsNotAskedForEver() =
        scope.runTest {
            answer = null

            assertNull(refreshed())
            advanceUntilIdle()

            assertTrue(asked.size in 2..60)
        }
}
