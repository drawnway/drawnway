package app.drawnway.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomTest {
    // Width of the panel content and height of the window of the upright phones that must look as designed.
    private val phones = listOf(320f to 640f, 351f to 800f, 372f to 915f)
    private val letters = listOf(1f, 1.15f, 1.3f)

    @Test
    fun `an upright phone keeps its layout`() {
        for ((width, height) in phones) {
            for (scale in letters) {
                assertFalse(isTight(width, scale))
                assertFalse(stacks(width, scale))
                assertEquals(TripHead.OneRow, tripHead(width, scale))
                assertEquals(0f, tripMapRoomDp(height, scale))
                assertEquals(junctionRoom(beside = false, fontScale = 1f), junctionRoom(beside = false, fontScale = scale))
            }
        }
    }

    @Test
    fun `the head of the trip breaks up as the panel beside the map narrows`() {
        assertEquals(TripHead.ButtonsBelow, tripHead(280f, 1f))
        assertEquals(TripHead.StatusBelow, tripHead(280f, 2f))
        assertEquals(TripHead.AllBelow, tripHead(250f, 2f))
        assertEquals(TripHead.AllBelow, tripHead(160f, 1f))
        assertEquals(TripHead.OneRow, tripHead(380f, 1f))
    }

    @Test
    fun `buttons stack in a narrow split screen and with large letters`() {
        assertTrue(stacks(160f, 1f))
        assertTrue(stacks(320f, 2f))
        assertFalse(stacks(280f, 1f))
    }

    @Test
    fun `a trip leaves the map some room in a low window or with large letters`() {
        assertTrue(tripMapRoomDp(320f, 1f) > 0f)
        assertTrue(tripMapRoomDp(800f, 2f) > 0f)
    }

    @Test
    fun `start is held where enough is left to scroll over it`() {
        // A phone on its side.
        assertTrue(keepsPinned(360f, 1f))
        assertFalse(keepsPinned(360f, 2f))
        assertFalse(keepsPinned(192f, 1f))
    }

    @Test
    fun `the picture of a junction asks for more room as the letters grow`() {
        assertTrue(junctionRoom(beside = false, fontScale = 2f) > 390.dp)
        assertTrue(junctionRoom(beside = true, fontScale = 2f) > 240.dp)
    }

    @Test
    fun `the banner keeps to few lines only over a low map`() {
        assertFalse(crowdsBanner(420f, 1f))
        assertFalse(crowdsBanner(360f, 1.3f))
        assertTrue(crowdsBanner(360f, 2f))
        assertTrue(crowdsBanner(140f, 1f))
    }

    @Test
    fun `the buttons over a trip never cover the turn nor each other`() {
        assertEquals(LowButtonsPlace.Stacked, lowButtonsPlace(360f, 420f, beside = false))
        assertEquals(LowButtonsPlace.Aside, lowButtonsPlace(360f, 280f, beside = false))
        assertEquals(LowButtonsPlace.Stacked, lowButtonsPlace(200f, 280f, beside = false))
        assertEquals(LowButtonsPlace.None, lowButtonsPlace(320f, 150f, beside = false))
        assertEquals(LowButtonsPlace.Aside, lowButtonsPlace(480f, 200f, beside = true))
    }

    @Test
    fun `a trip always has the button of the menu, on the map or in the panel`() {
        for (windowDp in 300..1000 step 20) {
            // The least the map gets, which is what decides whether its buttons are there.
            for (scale in listOf(1f, 2f)) {
                val mapDp = tripMapRoomDp(windowDp.toFloat(), scale)
                val onMap = mapDp == 0f || lowButtonsPlace(360f, mapDp, beside = false) != LowButtonsPlace.None
                assertTrue("$windowDp at $scale", onMap || menuInTripPanel(windowDp.toFloat(), beside = false))
            }
        }
        assertFalse(menuInTripPanel(360f, beside = true))
        assertEquals(TripHead.ButtonsBelow, tripHead(380f, 1f, menu = true))
        assertEquals(TripHead.AllBelow, tripHead(280f, 2f, menu = true))
    }
}
