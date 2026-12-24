package app.drawnway

import app.drawnway.core.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ManyRoutesTest {
    private val scope = TestScope()
    private val kept = mutableListOf<String?>()
    private val threeLines = TrackQuestion(List(3) { Track(null, 900.0) }, byteArrayOf(3))

    private fun many(
        state: MutableStateFlow<UiState>,
        full: Boolean = false,
    ) = ManyRoutes(
        state,
        scope,
        read = { null },
        linesOf = { listOf("Coast", null, "Hills").map { LineFile(it, byteArrayOf(1)) } },
        keep = { _, name ->
            kept += name
            !full
        },
    )

    @Test
    fun everyLineOfAFileBecomesARouteWithAName() =
        scope.runTest {
            val state = MutableStateFlow(UiState(tracks = threeLines))

            many(state).openEachTrack(listOf("Line 1", "Line 2", "Line 3"))
            advanceUntilIdle()

            assertEquals(listOf("Coast", "Line 2", "Hills"), kept)
            assertEquals(RoutesBrought(added = 3, refused = 0), state.value.brought)
            assertNull(state.value.tracks)
            assertEquals(Phase.Idle, state.value.phase)
        }

    @Test
    fun whatCouldNotBeKeptIsTold() =
        scope.runTest {
            val state = MutableStateFlow(UiState(tracks = threeLines))

            many(state, full = true).openEachTrack(emptyList())
            advanceUntilIdle()

            assertEquals(RoutesBrought(added = 0, refused = 3), state.value.brought)
        }

    @Test
    fun aTripIsNotDisturbed() =
        scope.runTest {
            val driving = UiState(phase = Phase.Driving, tracks = threeLines)
            val state = MutableStateFlow(driving)

            many(state).openEachTrack(emptyList())
            advanceUntilIdle()

            assertEquals(driving, state.value)
            assertEquals(emptyList<String?>(), kept)
        }
}
