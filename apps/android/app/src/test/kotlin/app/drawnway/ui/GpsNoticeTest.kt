package app.drawnway.ui

import app.drawnway.R
import app.drawnway.nav.GpsSight
import app.drawnway.nav.sightOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsNoticeTest {
    @Test
    fun `only a GPS that is off, silent or weak is told of`() {
        assertEquals(R.string.gps_off, gpsWords(GpsSight.Off))
        assertEquals(R.string.gps_silent, gpsWords(GpsSight.Silent))
        assertEquals(R.string.gps_weak, gpsWords(GpsSight.Weak))
        assertNull(gpsWords(GpsSight.Unknown))
        assertNull(gpsWords(GpsSight.Seen))
    }

    @Test
    fun `a vague position is no sight of the vehicle, and is told of only after the wait`() {
        assertEquals(GpsSight.Seen, sightOf(usable = true, waited = false))
        assertNull(sightOf(usable = false, waited = false))
        assertEquals(GpsSight.Weak, sightOf(usable = false, waited = true))
    }
}
