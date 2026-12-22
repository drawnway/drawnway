package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale

class RouteSketchTest {
    @Test
    fun aLineIsDrawnInsideTheSquareWithNorthUpAndItsShapeKept() {
        // Twice as far east as north, at the equator.
        val sketch = sketchOf(listOf(Point(0.0, 0.0), Point(0.0, 0.02), Point(0.01, 0.02)))
        assertEquals(listOf(0f, 0.75f, 1f, 0.75f, 1f, 0.25f), sketch)
    }

    @Test
    fun aLongLineIsCutDownToAFewPointsThatKeepBothEnds() {
        val line = List(10_000) { Point(it * 0.0001, it * 0.0001) }
        val sketch = sketchOf(line)
        assertEquals(SKETCH_POINTS * 2, sketch.size)
        // The line runs north-east: it starts at the bottom left and ends at the top right.
        assertEquals(1f, sketch[1], 0f)
        assertEquals(0f, sketch.last(), 0f)
        assertEquals(0f, sketch[0], 0.001f)
        assertEquals(1f, sketch[sketch.size - 2], 0.001f)
    }

    @Test
    fun aLineWithNoSizeHasNoDrawing() {
        assertTrue(sketchOf(listOf(Point(1.0, 1.0))).isEmpty())
        assertTrue(sketchOf(listOf(Point(1.0, 1.0), Point(1.0, 1.0))).isEmpty())
    }

    @Test
    fun aDrawingReadsBackAndAnythingElseIsNoDrawing() {
        val sketch = listOf(0f, 0.5f, 1f, 0.25f)
        assertEquals(sketch, sketchFrom(sketchText(sketch)))
        assertEquals(listOf(0f, 1f, 1f, 0f), sketchFrom("-3,7,1,0"))
        assertTrue(sketchFrom("").isEmpty())
        assertTrue(sketchFrom("0.1,0.2,0.3").isEmpty())
        assertTrue(sketchFrom("0.1,x,0.3,0.4").isEmpty())
        assertTrue(sketchFrom("NaN,0.2,0.3,0.4").isEmpty())
    }

    @Test
    fun routesAreListedInTheChosenOrder() {
        fun saved(
            name: String?,
            length: Double,
            added: Long,
        ) = SavedRoute(id = "$added", name = name, lengthMeters = length, turns = 0, addedAtMillis = added)
        val routes = listOf(saved("serra", 900.0, 1), saved(null, 100.0, 2), saved("Álamo", 500.0, 3))
        val collator = Collator.getInstance(Locale.forLanguageTag("pt-BR"))
        assertEquals(listOf(3L, 2L, 1L), routes.inOrder(RouteOrder.Newest, collator).map { it.addedAtMillis })
        assertEquals(listOf("Álamo", "serra", null), routes.inOrder(RouteOrder.Name, collator).map { it.name })
        assertEquals(listOf(100.0, 500.0, 900.0), routes.inOrder(RouteOrder.Length, collator).map { it.lengthMeters })
    }

    @Test
    fun aLineAcrossThe180thMeridianKeepsItsShape() {
        // One degree east along the equator, half a degree north at the end.
        val sketch = sketchOf(listOf(Point(0.0, 179.5), Point(0.0, -179.9), Point(0.5, -179.5)))
        assertEquals(0f, sketch[0], 0.001f)
        assertEquals(0.6f, sketch[2], 0.001f)
        assertEquals(1f, sketch[4], 0.001f)
    }
}
