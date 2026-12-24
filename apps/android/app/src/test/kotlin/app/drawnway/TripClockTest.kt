package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class TripClockTest {
    @Test
    fun theOffsetIsThatOfTheZoneAtThatMoment() {
        val winter = 1_768_478_400_000L // 2026-01-15 12:00 UTC
        val summer = 1_784_116_800_000L // 2026-07-15 12:00 UTC
        assertEquals((-300).toShort(), utcOffsetMinutes(winter, ZoneId.of("America/New_York")))
        assertEquals((-240).toShort(), utcOffsetMinutes(summer, ZoneId.of("America/New_York")))
        assertEquals(330.toShort(), utcOffsetMinutes(winter, ZoneId.of("Asia/Kolkata")))
    }
}
