package app.drawnway.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildingsTest {
    @Test
    fun buildingsAreRaisedOnlyWhenAskedForAndNotWhileSavingBattery() {
        assertFalse(buildingsRaised(were = true, wanted = false, saving = false, speedKph = 20.0))
        assertFalse(buildingsRaised(were = true, wanted = true, saving = true, speedKph = 20.0))
        assertTrue(buildingsRaised(were = false, wanted = true, saving = false, speedKph = 20.0))
        // Before a trip there is no speed, and one that is not a number hides nothing.
        assertTrue(buildingsRaised(were = false, wanted = true, saving = false, speedKph = null))
        assertTrue(buildingsRaised(were = false, wanted = true, saving = false, speedKph = Double.NaN))
    }

    @Test
    fun atSpeedTheyGoAndTheyComeBackOnlyWellBelowIt() {
        assertTrue(buildingsRaised(were = true, wanted = true, saving = false, speedKph = 60.0))
        assertFalse(buildingsRaised(were = true, wanted = true, saving = false, speedKph = 61.0))
        // Between the two speeds they stay as they were, so they do not flicker.
        assertFalse(buildingsRaised(were = false, wanted = true, saving = false, speedKph = 55.0))
        assertTrue(buildingsRaised(were = true, wanted = true, saving = false, speedKph = 55.0))
        assertTrue(buildingsRaised(were = false, wanted = true, saving = false, speedKph = 49.0))
    }
}
