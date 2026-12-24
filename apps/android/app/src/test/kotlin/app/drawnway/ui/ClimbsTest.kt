package app.drawnway.ui

import app.drawnway.UnitSystem
import app.drawnway.core.HeightAt
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ClimbsTest {
    @Test
    fun `the profile fills its box from the lowest place to the highest`() {
        val heights = listOf(HeightAt(0.0, 700.0), HeightAt(500.0, 800.0), HeightAt(1_000.0, 750.0))

        assertEquals(listOf(0f to 0f, 0.5f to 1f, 1f to 0.5f), profile(heights))
        assertEquals(emptyList<Pair<Float, Float>>(), profile(emptyList()))
    }

    @Test
    fun `flat ground is not drawn as a mountain`() {
        val top = profile(listOf(HeightAt(0.0, 700.0), HeightAt(1_000.0, 701.0))).maxOf { it.second }
        assertEquals(true, top < 0.2f)
    }

    @Test
    fun `a height is told in the units in use, never in kilometers`() {
        assertEquals("1,250 m", heightText(1_250.0, UnitSystem.Metric, Locale.US))
        assertEquals("328 ft", heightText(100.0, UnitSystem.Imperial, Locale.US))
    }
}
