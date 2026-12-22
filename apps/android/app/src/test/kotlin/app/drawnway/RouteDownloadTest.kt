package app.drawnway

import app.drawnway.core.MapArea
import app.drawnway.core.RouteAreas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_000_000_000_000L

class RouteDownloadTest {
    private val first = MapArea(0.0, 0.0, 1.0, 1.0)
    private val second = MapArea(1.0, 1.0, 2.0, 2.0)
    private val third = MapArea(2.0, 2.0, 3.0, 3.0)
    private val cut = RouteAreas(listOf(first, second, third), complete = true)

    /** Each kept box is ten kilometers of route. */
    private fun plan(
        done: Set<MapArea> = emptySet(),
        tooHeavy: Set<MapArea> = emptySet(),
        cut: RouteAreas = this.cut,
        tiles: ULong = 100uL,
    ) = planRoute(cut, done, tooHeavy, { tiles }, { it.size * 10_000.0 })

    private fun part(
        id: Long,
        covered: Double = 10_000.0,
        whole: Boolean = false,
        keptAtMs: Long = NOW,
        current: Boolean = true,
        route: String = "a",
    ) = OfflineArea(id, "Coast", 100, first, current, RoutePiece(route, keptAtMs, covered, 30_000.0, whole))

    private fun stateOf(vararg parts: OfflineArea) = UiState(maps = parts.toList())

    @Test
    fun oneDownloadTakesTheMissingPartsInOrderAndSaysWhichIsTheLast() {
        val all = plan()
        assertEquals(listOf(first, second, third), all.map { it.area })
        assertEquals(listOf(10_000.0, 20_000.0, 30_000.0), all.map { it.coveredMeters })
        assertEquals(listOf(false, false, true), all.map { it.whole })
        assertEquals(listOf(second, third), plan(done = setOf(first)).map { it.area })
        assertTrue(plan(done = setOf(first, second, third)).isEmpty())
    }

    @Test
    fun oneDownloadStopsAtTheTileLimit() {
        val half = (MAX_TILES_PER_DOWNLOAD / 2).toULong()
        val taken = plan(tiles = half)
        assertEquals(listOf(first, second), taken.map { it.area })
        assertTrue(taken.none { it.whole })
        // A box that cannot be measured counts as the largest number: it must not wrap the sum.
        assertTrue(plan(tiles = ULong.MAX_VALUE).isEmpty())
    }

    @Test
    fun aRouteWithAPartPassedOverOrCutShortIsNotWhole() {
        assertTrue(plan(tooHeavy = setOf(second)).none { it.whole })
        assertTrue(plan(cut = RouteAreas(cut.areas, complete = false)).none { it.whole })
    }

    @Test
    fun theMapOfARouteIsNotKeptDownloadingKeptOrPartly() {
        assertEquals(RouteMap.NotKept, routeMap("a", stateOf(part(1, route = "b")), NOW))
        assertEquals(RouteMap.Downloading(0.5f), routeMap("a", UiState(mapDownload = 0.5f, mapRoute = "a"), NOW))
        // A download of another route, or of an area, says nothing of this one.
        assertEquals(RouteMap.NotKept, routeMap("a", UiState(mapDownload = 0.5f, mapRoute = "b"), NOW))
        assertEquals(RouteMap.Partly(10_000.0, 30_000.0, stale = false), routeMap("a", stateOf(part(1)), NOW))
        // The newest part says how far the map reaches, whatever the order of the list.
        val whole = stateOf(part(2, covered = 30_000.0, whole = true), part(1))
        assertEquals(RouteMap.Kept(stale = false), routeMap("a", whole, NOW))
    }

    @Test
    fun anOldMapOrOneForOtherAddressesIsOfferedToBeRenewed() {
        val old = stateOf(part(1, whole = true, keptAtMs = NOW - MAP_STALE_MS - 1))
        assertEquals(RouteMap.Kept(stale = true), routeMap("a", old, NOW))
        assertEquals(RouteMap.Kept(stale = false), routeMap("a", old, NOW - 1))
        assertEquals(RouteMap.Kept(stale = true), routeMap("a", stateOf(part(1, whole = true, current = false)), NOW))
    }

    @Test
    fun aRouteThatIsGoneLeavesNothingToMarkOrList() {
        val state = stateOf(part(1), part(2, route = "b"))
        assertEquals(setOf("a", "b"), routeMaps(state, NOW).keys)
        val without = state.copy(maps = state.maps.filterNot { it.route?.routeId == "a" })
        assertEquals(setOf("b"), routeMaps(without, NOW).keys)
        assertEquals(listOf(listOf(2L)), keptEntries(without.maps).map { it.ids })
    }

    @Test
    fun thePartsOfOneRouteAreOneLineAndAnAreaIsItsOwn() {
        val area = OfflineArea(9, "Area", 7, third)
        val entries = keptEntries(listOf(area, part(2), part(1, current = false)))
        assertEquals(listOf(listOf(9L), listOf(2L, 1L)), entries.map { it.ids })
        assertEquals(listOf(7L, 200L), entries.map { it.bytes })
        assertEquals(listOf(false, true), entries.map { it.outdated })
    }

    @Test
    fun whatAPartSaysOfItsRouteIsReadBackAsItWas() {
        val piece = RoutePiece("0a1b", NOW, 12_345.6, 30_000.0, whole = true)
        val mark = KeptMark("Coast, the long way", first, "a1b2", done = true, piece)
        assertEquals(mark, decodeKept(encodeKept(mark)))
        assertNull(decodeKept(listOf("2", "done", "0,0,1,1", "a1b2", "not a piece", "name").joinToString("\n").encodeToByteArray()))
        assertNull(decodeKept("2\ndone".encodeToByteArray()))
    }
}
