package app.drawnway.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FitEdgesTest {
    private val margins = Margins(side = 80, top = 216)

    @Test
    fun aRouteKeepsClearOfTheMarginsAndOfWhatIsOverTheMap() {
        assertArrayEquals(intArrayOf(80, 216, 80, 80), fitEdges(2_000, margins, 0 to 0, below = 0))
        assertArrayEquals(intArrayOf(480, 216, 130, 180), fitEdges(2_000, margins, 400 to 50, below = 100))
    }

    @Test
    fun onALowMapThereIsAlwaysRoomLeftForTheRoute() {
        for (below in listOf(0, 90, 184, 300, 480)) {
            val (_, top, _, bottom) = fitEdges(480, margins, 0 to 0, below)
            val free = 480 - below
            assertEquals(true, 480 - top - bottom >= free / 3)
        }
    }
}
