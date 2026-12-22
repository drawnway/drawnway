package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RoadMarks
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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
    private val state = MutableStateFlow(UiState(route = route("a"), saved = listOf(saved("a"))))

    private fun route(id: String) = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList(), id = id)

    private fun saved(id: String) = SavedRoute(id, name = null, lengthMeters = 900.0, turns = 2, addedAtMillis = 0)

    private fun kept(id: String) = File(disk.root, "$id.json")

    /** A core that reads an answer as one camera for each of its bytes. */
    private val roadside by lazy {
        Roadside(
            state,
            scope,
            StandardTestDispatcher(scope.testScheduler),
            ask = { query ->
                asked += query
                answer
            },
            core =
                RoadsideCore(
                    query = { "query" },
                    take = { bytes -> RoadMarks(cameras = bytes.map { Point(0.0, 0.0) }, signals = emptyList()) },
                ),
            folder = disk.root,
            wallClock = { now },
        )
    }

    private fun refreshed(): RoadMarks? {
        roadside.refresh()
        scope.advanceUntilIdle()
        return state.value.roadMarks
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
}
