package app.drawnway.ui

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLayoutTest {
    @Test
    fun thePanelGoesBesideTheMapWhereTheWindowIsLowOrWide() {
        // An upright phone keeps the panel under the map.
        assertFalse(panelBeside(411f, 914f))
        // The same phone on its side has no height for both.
        assertTrue(panelBeside(914f, 411f))
        // A tablet is wide enough either way up, and half of it in split screen is not.
        assertTrue(panelBeside(1280f, 800f))
        assertFalse(panelBeside(800f, 1280f))
        assertFalse(panelBeside(600f, 800f))
        // A window both low and narrow, as a small one in split screen, cannot fit two columns.
        assertFalse(panelBeside(500f, 300f))
    }

    @Test
    fun thePanelBesideTheMapIsAShareOfTheWindowWithinWhatItsButtonsNeed() {
        assertEquals(365.6f, panelWidthDp(914f), 0.01f)
        assertEquals(320f, panelWidthDp(640f), 0.01f)
        assertEquals(420f, panelWidthDp(1280f), 0.01f)
    }

    @Test
    fun anUprightPhoneKeepsTheBannerAcrossTheMapAndATabletBoundsIt() {
        assertEquals(BannerPlace(null, atStart = false), bannerPlace(411f, beside = false))
        assertEquals(BannerPlace(560f, atStart = false), bannerPlace(800f, beside = false))
    }

    @Test
    fun besideThePanelTheBannerKeepsToOneSideWhereTheVehicleStillFits() {
        assertEquals(BannerPlace(280f, atStart = true), bannerPlace(500f, beside = true))
        assertEquals(BannerPlace(400f, atStart = true), bannerPlace(900f, beside = true))
        assertEquals(BannerPlace(null, atStart = false), bannerPlace(400f, beside = true))
    }

    @Test
    fun withNothingAtTheSideTheCameraIsAsOnAnUprightPhone() {
        assertEquals(CameraFrame(0, 324, 0, 0f), cameraFrame(IntSize(1000, 1000), 100, 0.68f, 0, fromRight = false))
    }

    @Test
    fun theVehicleStandsInTheMiddleOfTheFreeMap() {
        val frame = cameraFrame(IntSize(1100, 500), 100, 0.68f, 500, fromRight = false)
        assertEquals(500, frame.left)
        assertEquals(0, frame.right)
        // The image's middle: half the room times one plus the bias, and half the image.
        assertEquals(800f, (1100 - 100) * (1 + frame.vehicleBias) / 2 + 50, 0.01f)
        val mirrored = cameraFrame(IntSize(1100, 500), 100, 0.68f, 500, fromRight = true)
        assertEquals(-frame.vehicleBias, mirrored.vehicleBias, 0f)
        assertEquals(500, mirrored.right)
    }

    @Test
    fun aMapNotMeasuredYetHasNoPadding() {
        assertEquals(CameraFrame(0, 0, 0, 0f), cameraFrame(IntSize.Zero, 100, 0.68f, 500, fromRight = false))
    }
}
