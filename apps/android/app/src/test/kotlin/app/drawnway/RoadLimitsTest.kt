package app.drawnway

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class RoadLimitsTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())
    private val allowed = Preferences(onlineLookups = true)
    private val state = MutableStateFlow(UiState(route = route("a"), saved = listOf(saved("a")), preferences = allowed))
    private var io: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler)
    private var online = true
    private var asked = 0

    /** The route the core holds. The screen hears of a new one a moment later. */
    private var loaded = 7uL
    private val restored = mutableListOf<String>()

    private fun route(id: String) = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList(), id = id, load = 7uL)

    private fun saved(id: String) = SavedRoute(id, name = null, lengthMeters = 900.0, turns = 2, addedAtMillis = 0)

    private fun kept(id: String) = File(disk.root, "$id.limits")

    /** A core that keeps the answer as it came, and refuses a kept file that says it is damaged. */
    private val limits by lazy {
        RoadLimitsKeeper(
            state,
            scope,
            io,
            online = { online },
            ask = {
                asked++
                "answer".toByteArray()
            },
            core =
                RoadLimitsCore(
                    requests = { load -> listOf("request $load") },
                    take = { load, answer -> answer.takeIf { load == loaded } },
                    restore = { load, bytes ->
                        restored += bytes.decodeToString()
                        load == loaded && bytes.decodeToString() !in listOf("damaged", "older")
                    },
                ),
            folder = disk.root,
        )
    }

    private fun refresh() {
        limits.refresh()
        scope.advanceUntilIdle()
    }

    private fun retry() {
        limits.retry()
        scope.advanceUntilIdle()
    }

    @Test
    fun aRouteIsAskedAboutOnceAndReadFromTheDeviceAfterwards() =
        scope.runTest {
            refresh()
            assertEquals("answer", kept("a").readText())

            online = false
            refresh()
            retry()

            assertEquals(1, asked)
            assertEquals(listOf("answer"), restored)
        }

    @Test
    fun aRouteOpenedOfflineIsAskedAboutWhenTheTripStarts() =
        scope.runTest {
            online = false
            refresh()
            assertEquals(0, asked)

            online = true
            retry()
            retry()

            assertEquals(1, asked)
        }

    @Test
    fun aFileOfTheOlderFormIsAskedForOnceMoreAndNeverOffline() =
        scope.runTest {
            kept("a").writeText("older")
            online = false
            refresh()
            assertEquals(0, asked)
            assertEquals("older", kept("a").readText())

            online = true
            refresh()
            refresh()

            assertEquals(1, asked)
            assertEquals("answer", kept("a").readText())
        }

    @Test
    fun anAnswerThatComesAfterAnotherRouteWasLoadedIsNotKept() =
        scope.runTest {
            loaded = 8uL

            refresh()

            assertEquals(1, asked)
            assertFalse(kept("a").exists())
        }

    @Test
    fun aDamagedFileIsAskedForAgain() =
        scope.runTest {
            kept("a").writeText("damaged")

            refresh()

            assertEquals(1, asked)
            assertEquals("answer", kept("a").readText())
        }

    @Test
    fun theJunctionPictureAloneSendsNoRoadRoute() =
        scope.runTest {
            val pictures = state.value.preferences.copy(roadLimits = false, roughAlerts = false, junctionView = true)
            state.value = state.value.copy(route = route("a").copy(calculated = true), preferences = pictures)

            refresh()
            retry()

            assertEquals(0, asked)
        }

    @Test
    fun aDrawnRouteIsAskedAboutForItsCheckAlone() =
        scope.runTest {
            state.value = state.value.copy(preferences = allowed.copy(roadLimits = false, roughAlerts = false))

            refresh()

            assertEquals(1, asked)
            assertEquals(
                "answer",
                limits.roads.value
                    ?.kept
                    ?.decodeToString(),
            )
        }

    @Test
    fun nothingIsAskedWithoutConsent() =
        scope.runTest {
            state.value = state.value.copy(preferences = Preferences())

            refresh()
            retry()

            assertEquals(0, asked)
            assertEquals(null, limits.roads.value)
        }

    @Test
    fun withoutConsentWhatIsOnTheDeviceIsStillRead() =
        scope.runTest {
            kept("a").writeText("kept")
            state.value = state.value.copy(preferences = Preferences())

            refresh()

            assertEquals(0, asked)
            assertEquals(listOf("kept"), restored)
        }

    @Test
    fun theRoughWarningAloneStillAsksAboutTheRoads() =
        scope.runTest {
            state.value = state.value.copy(preferences = state.value.preferences.copy(roadLimits = false))

            refresh()

            assertEquals(1, asked)
        }

    @Test
    fun whatWasKeptForARouteGoneFromTheLibraryIsDropped() =
        scope.runTest {
            kept("gone").writeText("left behind")

            refresh()

            assertFalse(kept("gone").exists())
            assertTrue(kept("a").exists())
        }

    @Test
    fun aCorrectedLineKeepsItsLimitsApartFromTheLineAsDrawn() =
        scope.runTest {
            kept("a").writeText("drawn")
            state.value = state.value.copy(route = route("a").copy(corrected = true))

            refresh()

            assertEquals("drawn", kept("a").readText())
            assertEquals("answer", kept("a-fixed").readText())
        }

    @Test
    fun theFilesAreTouchedByOneLoadAtATime() =
        scope.runTest {
            val held = HeldDispatcher()
            io = held

            // The second load replaces the first one while that is still at its file.
            refresh()
            refresh()

            val together = held.waiting.size
            // Let go before the check, or the test would wait for them.
            while (held.waiting.isNotEmpty()) {
                held.waiting.removeFirst().run()
                scope.advanceUntilIdle()
            }

            assertEquals(1, together)
        }
}

/** Runs nothing: what it is given waits. */
private class HeldDispatcher : CoroutineDispatcher() {
    val waiting = ArrayDeque<Runnable>()

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        waiting.addLast(block)
    }
}
