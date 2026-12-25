package app.drawnway

import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Public landmarks of Paris.
private val LOUVRE = Point(48.8606, 2.3376)
private val CONCORDE = Point(48.8656, 2.3212)
private val ARC = Point(48.8738, 2.2950)

private fun spot(
    id: UInt,
    at: Point = LOUVRE,
    enabled: Boolean = true,
) = RefusedEntry(id = id, name = null, enabled = enabled, place = RefusedPlace.Spot(at))

class RefusedListTest {
    @Test
    fun eachKindHasItsOwnLimit() {
        val spots = List(MAX_KEPT_AVOIDED) { spot(it.toUInt() + 1u, Point(48.0 + it * 0.001, 2.0)) }

        assertEquals(Addition.Full(RefusedKind.Spot), spots.adding(RefusedPlace.Spot(ARC), null))
        assertTrue(spots.adding(RefusedPlace.Area(listOf(LOUVRE, CONCORDE, ARC)), null) is Addition.Added)
    }

    @Test
    fun aPlaceThereAlreadyIsSwitchedOnAndNotAddedAgain() {
        val off = listOf(spot(7u, enabled = false))

        assertEquals(Addition.SwitchedOn(listOf(spot(7u)), 7u), off.adding(RefusedPlace.Spot(LOUVRE), null))
        assertEquals(Addition.AlreadyThere, listOf(spot(7u)).adding(RefusedPlace.Spot(LOUVRE), "Louvre"))
    }

    @Test
    fun undoTakesBackOnlyItsOwnChange() {
        val list = listOf(spot(1u), spot(2u, ARC))

        assertEquals(listOf(spot(2u, ARC)), list.undone(RefusedUndo.Added(1u)))
        assertEquals(listOf(spot(1u, enabled = false), spot(2u, ARC)), list.undone(RefusedUndo.SwitchedOn(1u)))
        assertEquals(list, listOf(spot(2u, ARC)).undone(RefusedUndo.Deleted(spot(1u), 0)))
    }

    @Test
    fun anEntryBroughtBackDoesNotTakeAnIdInUse() {
        val now = listOf(spot(1u, ARC))

        assertEquals(listOf(spot(0u), spot(1u, ARC)), now.undone(RefusedUndo.Deleted(spot(1u), 0)))
    }

    @Test
    fun cornersAreAddedToTheLimitAndTakenBackOneByOne() {
        var draft = AreaDraft()
        repeat(MAX_CORNERS + 1) { draft = draft.tap(Point(48.0 + it * 0.001, 2.0)) }

        assertEquals(MAX_CORNERS, draft.corners.size)
        assertEquals(MAX_CORNERS - 1, draft.undo().corners.size)
    }

    @Test
    fun aCircleMovesWithATapAndBecomesCorners() {
        val draft = AreaDraft(AreaShape.Circle, center = LOUVRE).tap(ARC)

        assertEquals(ARC, draft.center)
        assertTrue(draft.polygon().size in MIN_CORNERS..MAX_CORNERS)
    }

    @Test
    fun aCircleAcrossTheDateLineStaysOnTheGlobe() {
        assertTrue(circleAround(Point(0.0, 179.9999), 1000).all { it.lng in -180.0..180.0 })
    }

    @Test
    fun theThirdTapStartsThePartAgain() {
        val marked = StretchMarks().tap(LOUVRE).tap(CONCORDE)

        assertEquals(StretchMarks(LOUVRE, CONCORDE), marked)
        assertEquals(StretchMarks(ARC), marked.tap(ARC))
    }

    private var list = emptyList<RefusedEntry>()
    private var problem: AreaProblem? = null

    private val anyRoad =
        object : StreetPlaces {
            override val numbers: UIntRange? = null

            override suspend fun at(number: UInt): Point? = null

            override suspend fun part(
                from: Point,
                to: Point,
                oneWay: Boolean,
            ) = StreetPart.Found(RefusedPlace.Street(points = emptyList(), stretch = listOf(from, to), oneWay = oneWay))
        }

    private val streets =
        object : RefusedStreets {
            override suspend fun find(text: String): PlaceSearch = PlaceSearch.Found(emptyList())

            override suspend fun whole(street: FoundPlace): List<Point> = listOf(street.point)

            override suspend fun map(street: FoundPlace): StreetPlaces = error("not asked")

            override val road: StreetPlaces get() = anyRoad
        }

    private val editor =
        RefusedListEditor(
            CoroutineScope(Dispatchers.Unconfined),
            entries = { list },
            save = { changed ->
                var next = changed.maxOfOrNull { it.id } ?: 0u
                list = changed.map { if (it.id == 0u) it.copy(id = ++next) else it }
                true
            },
            streets = streets,
            check = { problem },
        )

    @Test
    fun aSpotIsKeptAtOnceAndCanBeUndone() {
        editor.refuseSpot(LOUVRE, "Louvre")
        assertEquals(1, list.size)

        editor.undo()

        assertEquals(emptyList<RefusedEntry>(), list)
        assertNull(editor.notice.value)
    }

    @Test
    fun aStretchStartedOnTheMapGoesBackThereOnceSaved() {
        editor.addStretch(LOUVRE, "Rue de Rivoli")
        editor.street.tap(CONCORDE)
        editor.street.save()

        assertEquals("Rue de Rivoli", list.single().name)
        assertNull(editor.screen.value)
    }

    @Test
    fun aStretchStartedFromTheListGoesBackToTheList() {
        editor.open()
        editor.addStretch()
        editor.back()

        assertEquals(RefusedScreen.Overview, editor.screen.value)
    }

    @Test
    fun anAreaThatCrossesItselfIsNotSaved() {
        problem = AreaProblem.CrossesItself
        editor.addArea(LOUVRE)

        editor.saveArea()

        assertEquals(emptyList<RefusedEntry>(), list)
    }

    @Test
    fun anAreaTooLargeToGoAroundIsKeptAllTheSame() {
        problem = AreaProblem.OnlyTold
        editor.addArea(LOUVRE)

        editor.saveArea()

        assertTrue(list.single().place is RefusedPlace.Area)
    }

    @Test
    fun savingAnAreaFromTheMapLeavesTheList() {
        editor.addArea(LOUVRE)

        editor.saveArea()

        assertTrue(list.single().place is RefusedPlace.Area)
        assertNull(editor.screen.value)
    }

    @Test
    fun atTheLimitNothingOpensAndTheDriverIsTold() {
        list = List(MAX_KEPT_AREAS) { RefusedEntry(it.toUInt() + 1u, null, true, RefusedPlace.Area(listOf(LOUVRE, CONCORDE, ARC))) }
        editor.open()

        editor.addArea(null)

        assertEquals(RefusedScreen.Overview, editor.screen.value)
        assertEquals(RefusedMessage.Full(RefusedKind.Area), editor.notice.value?.message)
    }
}
