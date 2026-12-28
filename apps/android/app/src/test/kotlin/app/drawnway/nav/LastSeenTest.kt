package app.drawnway.nav

import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LastSeenTest {
    private var now = 10_000uL
    private val seen = LastSeen(isUsable = { it <= 50.0 }) { now }

    @Test
    fun `the position of the trip serves for a moment and an old one does not`() {
        assertNull(seen.point())
        seen.saw(fix(-23.5614, accuracyM = 5.0))

        now += 1_500uL
        assertEquals(Point(-23.5614, -46.6559), seen.point())

        now += 5_000uL
        assertNull(seen.point())
    }

    @Test
    fun `a vague position does not take the place of a good one`() {
        seen.saw(fix(-23.5614, accuracyM = 5.0))
        seen.saw(fix(-23.5700, accuracyM = 300.0))

        assertEquals(Point(-23.5614, -46.6559), seen.point())
    }

    private fun fix(
        lat: Double,
        accuracyM: Double,
    ) = LocationFix(lat = lat, lng = -46.6559, accuracyM = accuracyM, speedMps = null, bearingDeg = null, timeMs = now)
}
