package app.drawnway.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import app.drawnway.ui.PictureSide.Left
import app.drawnway.ui.PictureSide.Right
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JunctionPlaceTest {
    /** The top of an upright map 400 wide, with the vehicle at the middle, lower down. */
    private val slot = Rect(0f, 100f, 400f, 100f)
    private val size = Size(150f, 130f)
    private val vehicle = Offset(200f, 600f)

    private fun side(
        way: List<Offset>,
        now: PictureSide? = null,
        preferred: PictureSide = Left,
    ) = pictureSide(listOf(vehicle) + way, slot, size, clearPx = 10f, preferred, now)

    @Test
    fun thePictureGoesAwayFromWhereTheRouteLeaves() {
        assertEquals(Left, side(listOf(Offset(200f, 160f), Offset(390f, 160f))))
        assertEquals(Right, side(listOf(Offset(200f, 160f), Offset(10f, 160f)), preferred = Right))
    }

    @Test
    fun aSideTheRouteRunsThroughIsNotTakenEvenWhenPreferred() {
        assertEquals(Right, side(listOf(Offset(200f, 160f), Offset(10f, 160f)), preferred = Left))
        // Straight across both, with every point outside of them.
        assertNull(side(listOf(Offset(200f, 160f), Offset(-50f, 160f), Offset(450f, 170f))))
    }

    @Test
    fun itStaysOnItsSideUntilTheRouteComesNear() {
        assertEquals(Right, side(listOf(Offset(200f, 0f)), now = Right))
        // 15 beside the left picture: near enough not to go there, and not to leave it.
        assertEquals(Right, side(listOf(Offset(165f, 300f), Offset(165f, 0f)), preferred = Left))
        assertEquals(Left, side(listOf(Offset(165f, 300f), Offset(165f, 0f)), now = Left, preferred = Right))
    }

    @Test
    fun acrossTheMapThePicturesLeaveTheMiddleFree() {
        val density = Density(2f)
        val slotPx = 672f
        val width = density.pictureWidth(slotPx, aside = false)
        assertEquals(264f, width, 0.01f)
        assertTrue(slotPx - 2 * width >= 2 * 72f)
        assertEquals(slotPx * 0.56f, density.pictureWidth(slotPx, aside = true), 0.01f)
        assertEquals(0f, density.pictureWidth(0f, aside = false), 0f)
    }
}
