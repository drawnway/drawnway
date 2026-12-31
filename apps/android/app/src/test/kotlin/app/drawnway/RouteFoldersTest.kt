package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RouteFoldersTest {
    @get:Rule
    val disk = TemporaryFolder()

    private fun route(
        id: String,
        folder: InFolder? = null,
    ) = SavedRoute(id, "Route $id", lengthMeters = 900.0, turns = 2, addedAtMillis = 1, folder = folder)

    /** Three days of a journey, listed out of order, and a route in no folder. */
    private val coast = listOf(route("c"), route("a"), route("b"), route("x")).put("a", "Coast").put("b", "Coast").put("c", "Coast")
    private val journey = coast.inStages("Coast", listOf("a", "b", "c"))

    private fun List<SavedRoute>.stages() = filter { it.folder?.stage != null }.sortedBy { it.folder?.stage }.map { it.id }

    private fun List<SavedRoute>.firstNewSince(
        before: List<SavedRoute>,
        open: List<String> = emptyList(),
    ) = listRows(this, open, searching = false, byName = naturalOrder()).firstNew(before.keptAt())

    @Test
    fun theRowOfARouteJustKeptIsFound() {
        val before = listOf(route("a"), route("b"))

        // The two parts of a cut go on top of the list.
        assertEquals(0, (listOf(route("p1"), route("p2")) + before).firstNewSince(before))
        assertEquals(2, (before + route("last")).firstNewSince(before))
        // Kept once more, it goes back to the top.
        assertEquals(0, listOf(route("b").copy(addedAtMillis = 2), route("a")).firstNewSince(before))
        assertNull(before.firstNewSince(before))
        assertNull(before.drop(1).firstNewSince(before))
        // Read from the disk, not kept now.
        assertNull(before.firstNewSince(emptyList()))
    }

    @Test
    fun theFolderARouteWasJustPutInIsFound() {
        val before = listOf(route("a"), route("b"), route("c")).put("a", "Coast").put("b", "Hills")

        assertEquals(1, before.put("c", "Hills").firstNewSince(before))
        assertEquals(0, before.put("b", "Coast").firstNewSince(before))
        assertEquals(0, (before + route("d", InFolder("Coast"))).firstNewSince(before))
        // In an open folder the route itself is shown: the folder may be longer than the screen.
        assertEquals(2, before.put("c", "Coast").firstNewSince(before, open = listOf("Coast", "Hills")))
        // Taken out of its folder it is not a new route.
        assertNull(before.map { if (it.id == "b") it.copy(folder = null) else it }.firstNewSince(before))
    }

    @Test
    fun theNextStageIsOfferedAtTheArrivalOfTheOneBefore() {
        val arrived = { id: String, reversed: Boolean ->
            val route = LoadedRoute("Route", 900.0, 2, emptyList(), id = id, reversed = reversed)
            UiState(phase = Phase.Arrived, route = route, saved = journey).nextStage()?.id
        }
        assertEquals("b", arrived("a", false))
        assertEquals("c", arrived("b", false))
        assertNull(arrived("c", false))
        assertNull(arrived("x", false))
        assertNull(arrived("a", true))
        // A folder that is only a folder offers nothing.
        assertNull(coast.nextStage("a"))
    }

    @Test
    fun aStageThatWasDeletedIsPassedOver() {
        assertEquals("c", journey.filterNot { it.id == "b" }.nextStage("a")?.id)
    }

    @Test
    fun stagesAreMovedAndNoneIsLost() {
        assertEquals(listOf("b", "a", "c"), journey.stageMoved("a", 1).stages())
        assertEquals(listOf("a", "c", "b"), journey.stageMoved("c", -1).stages())
        assertEquals(listOf("a", "b", "c"), journey.stageMoved("a", -1).stages())
        assertEquals(journey, journey.stageMoved("x", 1))
        // A route put into a journey is its last stage.
        assertEquals(listOf("a", "b", "c", "x"), journey.put("x", "coast ").stages())
    }

    @Test
    fun aFolderRenamedToAnotherGoesIntoIt() {
        val two = coast.put("x", "Hills")

        assertEquals(setOf("Hills"), two.folderRenamed("Coast", "hills").mapNotNull { it.folder?.name }.toSet())
        assertEquals(setOf("COAST", "Hills"), two.folderRenamed("Coast", "COAST").mapNotNull { it.folder?.name }.toSet())
        assertEquals(two, two.folderRenamed("Coast", " "))
        assertEquals(listOf("a", "b", "c"), journey.folderRenamed("Coast", "Sea").stages())
    }

    @Test
    fun aClosedFolderIsOneRowAndASearchFindsWhatIsInside() {
        val rows = { open: List<String>, searching: Boolean -> listRows(journey, open, searching, naturalOrder<String>()).map { it.key } }

        assertEquals(listOf("folder Coast", "x"), rows(emptyList(), false))
        assertEquals(listOf("folder Coast", "a", "b", "c", "x"), rows(listOf("Coast"), false))
        assertEquals(listOf("c", "a", "b", "x"), rows(emptyList(), true))
    }

    @Test
    fun aFolderSurvivesANewLibraryAndTheSameFileBroughtInAgain() {
        val folder = File(disk.root, "routes")
        val file = "same".toByteArray()
        val drawn = LoadedRoute(name = "Day 1", lengthMeters = 900.0, turns = 2, line = emptyList())
        val id = RouteLibrary(folder).add(file, drawn, nowMillis = 1).first().id
        RouteLibrary(folder).arrange { put(id, "Coast").inStages("Coast", listOf(id)) }

        assertEquals(InFolder("Coast", 1), RouteLibrary(folder).list().single().folder)
        assertEquals(InFolder("Coast", 1), RouteLibrary(folder).add(file, drawn, nowMillis = 2).single().folder)
    }
}
