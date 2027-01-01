package app.drawnway

import app.drawnway.core.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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
        more: Boolean = false,
    ) = ManyRoutes<String>(
        state,
        scope,
        read = { null },
        linesOf = { FileLines(listOf("Coast", null, "Hills").map { LineFile(it, byteArrayOf(1)) }, more) },
        keep = { _, name, _ ->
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
    fun aFileWithMoreLinesThanAreReadSaysSo() =
        scope.runTest {
            val state = MutableStateFlow(UiState(tracks = threeLines))

            many(state, more = true).openEachTrack(emptyList())
            advanceUntilIdle()

            assertEquals(RoutesBrought(added = 3, refused = 1), state.value.brought)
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

    /** A library that keeps a route once, by its content, and a file per first byte of its uri. */
    private fun library(
        state: MutableStateFlow<UiState>,
        folders: MutableList<String?> = mutableListOf(),
        onKept: (ManyRoutes<String>) -> Unit = {},
        files: Map<String, ByteArray?>,
    ): ManyRoutes<String> {
        lateinit var many: ManyRoutes<String>
        many =
            ManyRoutes(
                state,
                scope,
                read = { files[it] },
                linesOf = { FileLines(listOf(LineFile(null, it))) },
                keep = { bytes, name, folder ->
                    val id = bytes.joinToString()
                    state.update { s -> if (s.saved.any { it.id == id }) s else s.copy(saved = s.saved + saved(id, name)) }
                    folders += folder
                    onKept(many)
                    true
                },
                nameOf = { uri -> "file${files.keys.indexOf(uri)}.gpx" },
            )
        return many
    }

    private fun saved(
        id: String,
        name: String?,
        folder: InFolder? = null,
    ) = SavedRoute(id, name, 100.0, 0, 0L, folder = folder)

    @Test
    fun theSummaryNamesWhatFailedAndWhatWasThereAlready() =
        scope.runTest {
            val (first, again, broken) = listOf("a", "b", "c")
            val state = MutableStateFlow(UiState())
            val many = library(state, files = linkedMapOf(first to byteArrayOf(1), again to byteArrayOf(1), broken to null))

            many.openFiles(listOf(first, again, broken))
            advanceUntilIdle()

            assertEquals(RoutesBrought(added = 2, refused = 1, known = 1, failed = listOf("file2")), state.value.brought)
            assertEquals(listOf("file0"), state.value.saved.map { it.name })
            assertNull(many.progress.value)
        }

    @Test
    fun stoppingKeepsWhatCameInAndBeginsNoOtherFile() =
        scope.runTest {
            val (first, second) = listOf("a", "b")
            val state = MutableStateFlow(UiState())
            val many = library(state, onKept = { it.stop() }, files = linkedMapOf(first to byteArrayOf(1), second to byteArrayOf(2)))

            many.openFiles(listOf(first, second))
            advanceUntilIdle()

            assertEquals(1, state.value.brought?.added)
            assertEquals(1, state.value.saved.size)
        }

    @Test
    fun aFolderTakesTheOneOfTheListThatHasItsName() =
        scope.runTest {
            val file = "a"
            val folders = mutableListOf<String?>()
            val state = MutableStateFlow(UiState(saved = listOf(saved("old", "Old", InFolder("Trips")))))

            library(state, folders, files = mapOf(file to byteArrayOf(1))).openFiles(listOf(file), "trips")
            advanceUntilIdle()

            assertEquals(listOf<String?>("Trips"), folders)
        }
}
