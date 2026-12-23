package app.drawnway

import app.drawnway.core.Point
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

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

    private val drawing =
        RouteDrawing(
            scope,
            dispatcher,
            byRoad = { from, end ->
                asked += from to end
                CompletableDeferred<List<Point>?>().also(answers::add).await()
            },
            open = { _, onKept -> opened += onKept },
        )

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

        drawing.save("Paris")
        assertEquals(0, opened.size)
        assertNotNull(drawing.drawing.value)

        answer(listOf(TOWER, ARCH))
        drawing.save("Paris")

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
}
