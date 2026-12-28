package app.drawnway

import app.drawnway.core.Point
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// Public landmarks of Paris.
private val TOWER = Point(48.8584, 2.2945)
private val ARCH = Point(48.8738, 2.2950)
private val LOUVRE = Point(48.8606, 2.3376)

@OptIn(ExperimentalCoroutinesApi::class)
class RouteDrawingTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val asked = mutableListOf<Pair<Point, Point>>()
    private val answers = mutableListOf<CompletableDeferred<List<Point>?>>()
    private val opened = mutableListOf<() -> Unit>()
    private val replaced = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private var writes = true
    private var replaces = true
    private var before: ByteArray? = null

    private var drafted: Drawing? = null

    @get:Rule
    val folder = TemporaryFolder()

    private fun drafts() =
        DrawingDrafts(
            File(folder.root, "draft"),
            DriveDispatchers(dispatcher, dispatcher, dispatcher, dispatcher),
            encode = {
                drafted = it
                byteArrayOf(1)
            },
            decode = { drafted },
        )

    private val drawing by lazy { drawingWith(drafts()) }

    private fun drawingWith(drafts: DrawingDrafts) =
        RouteDrawing(
            scope,
            dispatcher,
            byRoad = { leg ->
                asked += leg.from to leg.to
                CompletableDeferred<List<Point>?>().also(answers::add).await()?.let { SolvedLeg(it) }
            },
            files =
                DrawingFiles(
                    open = { _, onKept -> opened += onKept },
                    write = { _, old ->
                        before = old
                        byteArrayOf(1).takeIf { writes }
                    },
                    reopen = { id, _ ->
                        val saved = straight(TOWER, ARCH).copy(name = "Paris")
                        Reopened(saved, byteArrayOf(7), id.takeUnless { it == "other" }).takeUnless { id == "gone" }
                    },
                    replace = { id, _, name ->
                        replaces.also { if (it) replaced.add("$id $name") }
                    },
                    openSaved = { shown += it },
                    unreadable = {},
                ),
            drafts = drafts,
        )

    private fun straight(vararg points: Point) = points.fold(Drawing(followRoads = false)) { drawn, point -> drawn.add(point) }

    private fun save(name: String) {
        drawing.save(name, "Drawn")
        scope.runCurrent()
    }

    private fun add(point: Point) {
        drawing.edit { it.add(point) }
        scope.runCurrent()
    }

    private fun answer(line: List<Point>?) {
        answers.last().complete(line)
        scope.runCurrent()
    }

    @Test
    fun `legs are asked for one at a time, and one taken back before its turn not at all`() {
        drawing.start()
        add(TOWER)
        add(ARCH)
        add(LOUVRE)
        assertEquals(listOf(TOWER to ARCH), asked)

        drawing.edit { it.undo() }
        answer(listOf(TOWER, ARCH))

        assertEquals(listOf(TOWER to ARCH), asked)
        assertNull(drawing.drawing.value?.pending())
    }

    @Test
    fun `saving waits for the road, and the drawing stays until the route is kept`() {
        drawing.start()
        add(TOWER)
        add(ARCH)

        save("Paris")
        assertEquals(0, opened.size)
        assertNotNull(drawing.drawing.value)

        answer(listOf(TOWER, ARCH))
        save("Paris")

        assertNotNull(drawing.drawing.value)
        opened.single().invoke()
        assertNull(drawing.drawing.value)
    }

    @Test
    fun `an answer after the drawing was closed is dropped`() {
        drawing.start()
        add(TOWER)
        add(ARCH)

        drawing.close()
        answer(listOf(TOWER, ARCH))

        assertNull(drawing.drawing.value)
    }

    @Test
    fun `a saved route that is changed takes its own place and keeps the notes of its file`() {
        drawing.change("one")
        scope.runCurrent()
        add(LOUVRE)
        save("Paris")

        assertEquals(listOf("one Paris"), replaced)
        assertEquals(listOf<Byte>(7), before?.toList())
        assertEquals(0, opened.size)
        assertNull(drawing.drawing.value)
    }

    @Test
    fun `a route someone else drew is saved as another one`() {
        drawing.change("other")
        scope.runCurrent()
        save("Paris")

        assertEquals(1, opened.size)
        assertEquals(emptyList<String>(), replaced)
    }

    @Test
    fun `a file that cannot be written leaves the drawing and says so`() {
        writes = false
        drawing.show(straight(TOWER, ARCH))
        save("Paris")

        assertEquals(true, drawing.drawing.value?.saveFailed)
    }

    @Test
    fun `a drawing shown with a leg to find has it asked for`() {
        drawing.show(drawingOfParts(listOf(listOf(TOWER, ARCH), listOf(LOUVRE, TOWER))))
        scope.runCurrent()

        assertEquals(listOf(ARCH to LOUVRE), asked)
    }

    @Test
    fun `a saved route only looked at is opened and not written`() {
        drawing.change("one")
        scope.runCurrent()
        save("Paris")

        assertEquals(listOf("one"), shown)
        assertEquals(emptyList<String>(), replaced)
        assertNull(drawing.drawing.value)
    }

    @Test
    fun `a route that could not take its place keeps the drawing`() {
        replaces = false
        drawing.change("one")
        scope.runCurrent()
        save("Other")

        assertEquals(true, drawing.drawing.value?.saveFailed)
    }

    @Test
    fun `a drawing comes back after the app was closed under it, and not after it was given up`() {
        drawing.show(straight(TOWER, ARCH).copy(name = "Loop", incomplete = true))
        scope.advanceUntilIdle()

        val next = drawingWith(drafts())
        next.restore()
        scope.runCurrent()
        assertEquals(
            listOf(TOWER, ARCH),
            next.drawing.value
                ?.trace
                ?.points,
        )
        assertEquals("Loop", next.drawing.value?.name)
        assertEquals(true, next.drawing.value?.incomplete)

        next.close()
        scope.runCurrent()
        val last = drawingWith(drafts())
        last.restore()
        scope.runCurrent()
        assertNull(last.drawing.value)
    }

    @Test
    fun `a route slow to open does not take the place of what was drawn since`() {
        drawing.change("one")
        drawing.start()
        add(TOWER)

        assertEquals(
            listOf(TOWER),
            drawing.drawing.value
                ?.trace
                ?.points,
        )
    }

    @Test
    fun `the way to a saved route makes another one and leaves the saved one`() {
        drawing.wayTo("mine", reversed = false)
        scope.runCurrent()
        assertEquals(true, drawing.drawing.value?.asksStart)

        drawing.edit { it.joined(Spot(Point(48.9, 2.4)), join = null) }
        scope.runCurrent()
        answer(null)
        save("Mine from home")

        assertEquals(1, opened.size)
        assertEquals(emptyList<String>(), replaced)
        assertArrayEquals(byteArrayOf(7), before)
    }

    @Test
    fun `the way to a route goes on after the app was closed, still as another route`() {
        drawing.wayTo("mine", reversed = false)
        scope.runCurrent()
        scope.advanceUntilIdle()
        val again = drawingWith(drafts())
        again.restore()
        scope.advanceUntilIdle()

        again.save("Mine from home", "Drawn")
        scope.advanceUntilIdle()

        assertEquals(emptyList<String>(), replaced)
        assertArrayEquals(byteArrayOf(7), before)
    }

    @Test
    fun `a drawing that came back is not given up without asking, and an empty one is`() {
        drawing.show(straight(TOWER, ARCH).copy(past = emptyList()))
        scope.advanceUntilIdle()
        assertEquals(false, drawing.drawing.value?.losesWork)

        val next = drawingWith(drafts())
        next.restore()
        scope.runCurrent()
        assertEquals(true, next.drawing.value?.losesWork)
    }

    @Test
    fun `a drawing saved with no name is kept all the same`() {
        drawing.show(straight(TOWER, ARCH))
        scope.runCurrent()
        save("  ")
        assertEquals(1, opened.size)
    }

    @Test
    fun aRouteThatCannotBeReadBringsBackWhatItTookThePlaceOf() {
        var back = 0
        drawing.wayTo("gone", reversed = false) { back++ }
        scope.advanceUntilIdle()

        assertNull(drawing.drawing.value)
        assertEquals(1, back)
    }

    @Test
    fun leavingAWayToARouteBringsBackWhatItTookThePlaceOfOnce() {
        var back = 0
        drawing.wayTo("mine", reversed = false) { back++ }
        scope.advanceUntilIdle()
        assertNotNull(drawing.drawing.value)
        assertEquals(0, back)

        drawing.close()
        assertNull(drawing.drawing.value)
        assertEquals(1, back)

        drawing.wayTo("mine", reversed = false) { back++ }
        scope.advanceUntilIdle()
        drawing.close(bringBack = false)
        assertEquals("something else takes the screen", 1, back)

        drawing.start()
        drawing.close()
        assertEquals("another drawing has nothing to bring back", 1, back)
    }
}
