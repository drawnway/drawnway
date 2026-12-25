package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CorrectionFitsTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val line = listOf(Point(-23.5614, -46.6559), Point(-23.5660, -46.6510))

    private fun area(
        id: UInt,
        at: Point,
    ) = RefusedEntry(
        id = id,
        name = null,
        enabled = true,
        place = RefusedPlace.Area(listOf(at, Point(at.lat + 0.001, at.lng), Point(at.lat + 0.001, at.lng + 0.001))),
    )

    private val near = area(1u, line.first())
    private val alsoNear = area(2u, line.last())

    private fun fits(refused: List<RefusedEntry>) = CorrectionFits({ refused }, today = { "2026-12-25" }, lineOf = { line })

    @Test
    fun aCorrectionMadeForTheListOfNowFits() {
        assertTrue(fits(listOf(near))(listMark(listOf(near), line), ByteArray(0)))
        assertTrue(fits(emptyList())(null, ByteArray(0)))
    }

    @Test
    fun aCorrectionDoesNotFitOnceAStreetOnItsWayIsAvoidedOrLetGo() {
        val mark = listMark(listOf(near), line)

        assertFalse(fits(listOf(near, alsoNear))(mark, ByteArray(0)))
        assertFalse(fits(emptyList())(mark, ByteArray(0)))
    }

    @Test
    fun aCorrectionThatCannotBeReadDoesNotFit() {
        val broken = CorrectionFits({ listOf(near) }, lineOf = { throw CoreException.NoRoute() })

        assertFalse(broken(listMark(listOf(near), line), ByteArray(0)))
    }

    @Test
    fun aRouteIsSentAsDrawnWhenItsCorrectionIsOfAnotherList() =
        runTest {
            val library = RouteLibrary(File(disk.root, "routes"))
            val drawn = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = line, load = 1uL)
            val id = library.add("drawn".toByteArray(), drawn, nowMillis = 1).first().id
            library.keepFixed(id, false, "corrected".toByteArray(), listMark(listOf(near), line))
            var refused = listOf(near)
            val shelf =
                RouteShelf(
                    library,
                    this,
                    StandardTestDispatcher(testScheduler),
                    MutableStateFlow(UiState()),
                    File(disk.root, "shared"),
                    CorrectionFits({ refused }, lineOf = { line }),
                )

            assertEquals("corrected", shelf.inUse(id)?.second?.decodeToString())
            refused = listOf(near, alsoNear)
            assertEquals("drawn", shelf.inUse(id)?.second?.decodeToString())
        }
}
