package app.drawnway.ui

import app.drawnway.R
import app.drawnway.nav.GpsSight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsNoticeTest {
    @Test
    fun `only a GPS that is off or silent is told of`() {
        assertEquals(R.string.gps_off, gpsWords(GpsSight.Off))
        assertEquals(R.string.gps_silent, gpsWords(GpsSight.Silent))
        assertNull(gpsWords(GpsSight.Unknown))
        assertNull(gpsWords(GpsSight.Seen))
    }
}
