package app.drawnway.ui

import app.drawnway.core.DistanceUnit
import app.drawnway.core.ShownDistance
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.Locale

/** The rounding is the core's and is tested there. This is how a rounded value is written. */
@RunWith(Parameterized::class)
class FormatTest(
    private val shown: ShownDistance,
    private val localeTag: String,
    private val expected: String,
) {
    @Test
    fun writesTheDistance() {
        assertEquals(expected, formatShown(shown, Locale.forLanguageTag(localeTag)))
    }

    companion object {
        private fun shown(
            amount: Double,
            decimals: Int,
            unit: DistanceUnit,
        ) = ShownDistance(amount, decimals.toUByte(), unit)

        @JvmStatic
        @Parameterized.Parameters(name = "{0} in {1} reads {2}")
        fun cases(): List<Array<Any>> =
            listOf(
                arrayOf(shown(40.0, 0, DistanceUnit.METERS), "en-US", "40 m"),
                arrayOf(shown(950.0, 0, DistanceUnit.METERS), "pt-BR", "950 m"),
                // A whole value drops the zero, and the separator follows the locale.
                arrayOf(shown(1.0, 1, DistanceUnit.KILOMETERS), "en-US", "1 km"),
                arrayOf(shown(13.8, 1, DistanceUnit.KILOMETERS), "en-US", "13.8 km"),
                arrayOf(shown(13.8, 1, DistanceUnit.KILOMETERS), "pt-BR", "13,8 km"),
                arrayOf(shown(250.0, 0, DistanceUnit.KILOMETERS), "en-US", "250 km"),
                // Thousands are grouped the way the locale does it.
                arrayOf(shown(1_240.0, 0, DistanceUnit.MILES), "en-US", "1,240 mi"),
                arrayOf(shown(350.0, 0, DistanceUnit.FEET), "en-US", "350 ft"),
                arrayOf(shown(0.5, 1, DistanceUnit.MILES), "es", "0,5 mi"),
            )
    }
}
