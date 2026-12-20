package app.drawnway.ui

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test
    fun shortDistancesRoundToTenMeters() {
        assertEquals("0 m", formatDistance(3.0, Locale.US))
        assertEquals("10 m", formatDistance(7.0, Locale.US))
        assertEquals("40 m", formatDistance(42.0, Locale.US))
        assertEquals("90 m", formatDistance(94.0, Locale.US))
    }

    @Test
    fun mediumDistancesRoundToFiftyMeters() {
        assertEquals("100 m", formatDistance(97.0, Locale.US))
        assertEquals("600 m", formatDistance(612.0, Locale.US))
        assertEquals("950 m", formatDistance(960.0, Locale.US))
        assertEquals("950 m", formatDistance(974.0, Locale.US))
    }

    @Test
    fun aDistanceThatRoundsToAThousandMetersIsShownInKilometers() {
        assertEquals("1 km", formatDistance(975.0, Locale.US))
        assertEquals("1 km", formatDistance(994.0, Locale.US))
        assertEquals("1 km", formatDistance(994.0, Locale.forLanguageTag("pt-BR")))
    }

    @Test
    fun longDistancesUseKilometersInTheLocaleFormat() {
        assertEquals("1 km", formatDistance(996.0, Locale.US))
        assertEquals("13.8 km", formatDistance(13_840.0, Locale.US))
        assertEquals("13,8 km", formatDistance(13_840.0, Locale.forLanguageTag("pt-BR")))
        assertEquals("250 km", formatDistance(250_400.0, Locale.US))
    }

    @Test
    fun badValuesNeverCrash() {
        assertEquals("0 m", formatDistance(-5.0, Locale.US))
        assertEquals("0 m", formatDistance(Double.NaN, Locale.US))
    }
}
