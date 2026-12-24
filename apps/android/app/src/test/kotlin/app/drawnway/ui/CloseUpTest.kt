package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloseUpTest {
    private val town = followView(speedKph = 30.0, flat = false)
    private val fast = followView(speedKph = 100.0, flat = false)

    @Test
    fun `with no hard junction near the view is the usual one`() {
        assertEquals(town, closeUp(town, null))
        assertEquals(town, closeUp(town, Double.NaN))
        assertEquals(town, closeUp(town, 200.0))
    }

    @Test
    fun `the nearer the junction the closer and flatter the view, up to a limit`() {
        val views = listOf(80.0, 60.0, 45.0).map { closeUp(town, it) }
        assertTrue(views.zipWithNext().all { (far, near) -> near.zoom > far.zoom && near.tilt < far.tilt })
        assertEquals(closeUp(town, 5.0), closeUp(town, 0.0))
    }

    @Test
    fun `on a fast road the map starts to close in from farther`() {
        assertEquals(town, closeUp(town, 150.0))
        assertTrue(closeUp(fast, 150.0).zoom > fast.zoom)
    }

    @Test
    fun `a map seen from straight above stays so`() {
        assertEquals(0.0, closeUp(followView(30.0, flat = true), 40.0).tilt, 0.0)
    }

    @Test
    fun `the zoom goes to the new view in steps`() {
        assertEquals(17.0, zoomStep(null, 17.0), 0.0)
        assertEquals(17.45, zoomStep(17.0, 18.8), 1e-9)
        assertEquals(18.35, zoomStep(18.8, 17.5), 1e-9)
        assertEquals(17.2, zoomStep(17.0, 17.2), 0.0)
    }
}
