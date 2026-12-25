package app.drawnway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class RouteShelfTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())

    @Test
    fun theTurnsOfACorrectedLineAreNotWrittenOnTheRoute() =
        scope.runTest {
            val library = RouteLibrary(File(disk.root, "routes"))
            val drawn = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = emptyList(), load = 1uL)
            val saved = library.add("route".toByteArray(), drawn, nowMillis = 1)
            val corrected = drawn.copy(id = saved.first().id, corrected = true)
            val state = MutableStateFlow(UiState(route = corrected, saved = saved))
            val shelf = RouteShelf(library, scope, StandardTestDispatcher(testScheduler), state, File(disk.root, "shared"))

            shelf.counted(load = 1uL, turns = 7)
            advanceUntilIdle()

            assertEquals(7, state.value.route?.turns)
            assertEquals(listOf(2), library.list().map { it.turns })
        }

    @Test
    fun theRouteInUseIsTheCorrectedOneOnlyWhileItIsChosen() =
        scope.runTest {
            val library = RouteLibrary(File(disk.root, "routes"))
            val drawn = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = emptyList(), load = 1uL)
            val id = library.add("drawn".toByteArray(), drawn, nowMillis = 1).first().id
            val shelf =
                RouteShelf(library, scope, StandardTestDispatcher(testScheduler), MutableStateFlow(UiState()), File(disk.root, "shared"))

            assertEquals("drawn", shelf.inUse(id)?.second?.decodeToString())
            library.keepFixed(id, false, "corrected".toByteArray(), "")
            library.choose(id, false, true)
            assertEquals("corrected", shelf.inUse(id)?.second?.decodeToString())
            library.choose(id, false, false)
            assertEquals("drawn", shelf.inUse(id)?.second?.decodeToString())
            assertEquals(null, shelf.inUse("gone"))
        }

    @Test
    fun deletingEveryRouteKeepsTheOneThatIsOpen() {
        val library = RouteLibrary(File(disk.root, "routes"))
        val drawn = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList(), load = 1uL)
        library.add("one".toByteArray(), drawn, nowMillis = 1)
        val saved = library.add("two".toByteArray(), drawn, nowMillis = 2)
        assertEquals(saved.map { it.id }, UiState(saved = saved).routesToDelete())
        val open = saved.first().id
        assertEquals(listOf(saved.last().id), UiState(saved = saved, route = drawn.copy(id = open)).routesToDelete())
    }
}
