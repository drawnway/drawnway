package app.drawnway.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun aPanelUnderTheMapLeavesItRoomUnlessTheWindowIsTooLowToScrollIn() {
        assertEquals(502.7f, pinnedPanelDp(914f, beside = false) ?: 0f, 0.01f)
        assertNull(pinnedPanelDp(400f, beside = false))
        assertNull(pinnedPanelDp(914f, beside = true))
    }

    @Test
    fun theFirstScreenScrollsWhereItsRowsMayNotFit() {
        assertFalse(homeScrolls(windowDp = 914, fontScale = 1f, beside = false))
        assertTrue(homeScrolls(windowDp = 640, fontScale = 1f, beside = false))
        assertTrue(homeScrolls(windowDp = 914, fontScale = 1.3f, beside = false))
        assertFalse(homeScrolls(windowDp = 400, fontScale = 2f, beside = true))
        // One offer fits above the ways to start. With two of them those would be squeezed out.
        assertFalse(homeScrolls(windowDp = 914, fontScale = 1f, beside = false, offers = 1))
        assertTrue(homeScrolls(windowDp = 914, fontScale = 1f, beside = false, offers = 2))
    }

    @Test
    fun theMapOfTheFirstScreenKeepsItsRoomOrAShareOfALowWindow() {
        assertEquals(272f, leastMapDp(914f, 272f), 0.01f)
        assertEquals(256f, leastMapDp(640f, 272f), 0.01f)
    }

    @Test
    fun withLargeTextTheWholePanelScrolls() {
        assertTrue(pinsButtons(352f, fontScale = 1.3f))
        assertFalse(pinsButtons(352f, fontScale = 2f))
        assertFalse(pinsButtons(null, fontScale = 1f))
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
        val size = IntSize(1000, 1000)
        val frame = cameraFrame(size, 100, 0.75f, 0, fromRight = false)
        assertEquals(CameraFrame(0, 500, 0, 0f, 500f / 900f), frame)
        assertEquals(IntOffset(500, 750), frame.vehicleAt(size))
        // The image is placed by its bias, and its middle has to land where the camera looks.
        assertEquals(750f, (1000 - 100) * (1 + frame.vehicleDrop) / 2 + 50, 0.01f)
    }

    @Test
    fun onALowMapTheVehicleLeavesRoomBelowItAndNeverGoesAboveTheMiddle() {
        val low = IntSize(1000, 400)
        assertEquals(230, cameraFrame(low, 100, 0.75f, 0, fromRight = false, belowPx = 120).vehicleAt(low).y)
        assertEquals(200, cameraFrame(low, 100, 0.75f, 0, fromRight = false, belowPx = 300).vehicleAt(low).y)
    }

    @Test
    fun theVehicleStandsInTheMiddleOfTheFreeMap() {
        val frame = cameraFrame(IntSize(1100, 500), 100, 0.75f, 500, fromRight = false)
        assertEquals(500, frame.left)
        assertEquals(0, frame.right)
        // The image's middle: half the room times one plus the bias, and half the image.
        assertEquals(800f, (1100 - 100) * (1 + frame.vehicleBias) / 2 + 50, 0.01f)
        val mirrored = cameraFrame(IntSize(1100, 500), 100, 0.75f, 500, fromRight = true)
        assertEquals(-frame.vehicleBias, mirrored.vehicleBias, 0f)
        assertEquals(500, mirrored.right)
    }

    @Test
    fun aMapNotMeasuredYetHasNoPadding() {
        assertEquals(CameraFrame(0, 0, 0, 0f, 0f), cameraFrame(IntSize.Zero, 100, 0.75f, 500, fromRight = false))
    }
}
