package app.drawnway

import app.drawnway.core.AroundDue
import app.drawnway.core.Point
import app.drawnway.core.RoadTile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val DAY_MS = 24L * 60 * 60 * 1000

@OptIn(ExperimentalCoroutinesApi::class)
class ClosedRoadsTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())
    private var now = System.currentTimeMillis()
    private var allowed = true

    /** What is published. A name that is not here cannot be had. */
    private val published = mutableMapOf("tiles.txt" to "1/2\n1/3\n", "1/2.json" to "one", "1/3.json" to "two")
    private val asked = mutableListOf<String>()

    private val roads by lazy {
        ClosedRoads(
            disk.root.resolve("closed"),
            StandardTestDispatcher(scope.testScheduler),
            fetch = { path -> published[path]?.toByteArray().also { asked += path } },
            mayAsk = { allowed },
            wallClock = { now },
        )
    }

    private fun tile(
        x: Int,
        y: Int,
    ) = RoadTile(x.toUInt(), y.toUInt())

    private suspend fun textOf(
        vararg tiles: RoadTile,
        ask: Boolean = true,
    ) = roads.of(tiles.toList(), ask)?.files?.map { it.decodeToString() }

    @Test
    fun aTileThatIsNotListedHasNoneAndIsNotAskedFor() =
        scope.runTest {
            assertEquals(listOf("one"), textOf(tile(1, 2), tile(9, 9)))
            assertEquals(listOf("tiles.txt", "1/2.json"), asked)
        }

    @Test
    fun whatWasBroughtServesWithNoNetworkAlsoWhenOld() =
        scope.runTest {
            textOf(tile(1, 2))
            published.clear()
            asked.clear()

            assertEquals(listOf("one"), textOf(tile(1, 2)))
            assertEquals(emptyList<String>(), asked)

            now += 8 * DAY_MS
            val old = checkNotNull(roads.of(listOf(tile(1, 2)), ask = true))
            assertEquals(listOf("one"), old.files.map { it.decodeToString() })
            assertEquals(false, old.fresh)
        }

    @Test
    fun aTileThatCannotBeHadIsNotTakenForOneWithNoClosure() =
        scope.runTest {
            published -= "1/3.json"
            assertNull(textOf(tile(1, 2), tile(1, 3)))
        }

    @Test
    fun theNetworkIsLeftAloneForAWhileAfterItFailed() =
        scope.runTest {
            published.clear()
            repeat(3) { assertNull(textOf(tile(1, 2))) }
            assertEquals(listOf("tiles.txt"), asked)
            now += 61_000
            assertNull(textOf(tile(1, 2)))
            assertEquals(2, asked.size)
        }

    @Test
    fun nothingIsAskedForWithoutTheDriversLeave() =
        scope.runTest {
            allowed = false
            assertNull(textOf(tile(1, 2)))
            allowed = true
            assertNull(textOf(tile(1, 2), ask = false))
            assertEquals(emptyList<String>(), asked)
        }

    @Test
    fun theFilesOfARegionAreKeptForWhenThereIsNoNetwork() =
        scope.runTest {
            val outline = listOf(listOf(Point(1.0, 4.0), Point(-2.0, 3.0)), listOf(Point(0.0, 7.0)))
            val boxes = mutableListOf<Pair<Point, Point>>()
            roads.keepFor(listOf(outline, emptyList())) { low, high ->
                boxes += low to high
                listOf(tile(1, 2), tile(1, 3))
            }

            published.clear()
            assertEquals(listOf(Point(-2.0, 3.0) to Point(1.0, 7.0)), boxes)
            assertEquals(listOf("one", "two"), textOf(tile(1, 2), tile(1, 3)))
        }

    @Test
    fun theCoreIsHandedTheFilesItWants() =
        scope.runTest {
            val here = Point(1.0, 2.0)
            var due: AroundDue? = AroundDue(here, listOf(tile(1, 3)))
            val handed = mutableListOf<Pair<List<String>, Point>>()
            val around =
                ClosedAround(this, roads, due = { due.also { due = null } }) { files, at ->
                    handed += files.map { it.decodeToString() } to at
                }
            repeat(3) {
                around.follow()
                testScheduler.advanceUntilIdle()
            }
            assertEquals(listOf(listOf("two") to here), handed)
        }
}
