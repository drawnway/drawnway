package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.Locale

@RunWith(Parameterized::class)
class FormatTest(
    private val meters: Double,
    private val localeTag: String,
    private val expected: String,
) {
    @Test
    fun writesTheDistance() {
        assertEquals(expected, formatDistance(meters, Locale.forLanguageTag(localeTag)))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} m in {1} reads {2}")
        fun cases(): List<Array<Any>> =
            listOf(
                // Below 95 m the step is 10 m, and a distance under 5 m is zero.
                arrayOf(3.0, "en-US", "0 m"),
                arrayOf(7.0, "en-US", "10 m"),
                arrayOf(42.0, "en-US", "40 m"),
                arrayOf(94.0, "en-US", "90 m"),
                // From 95 m the step is 50 m.
                arrayOf(95.0, "en-US", "100 m"),
                arrayOf(97.0, "en-US", "100 m"),
                arrayOf(612.0, "en-US", "600 m"),
                arrayOf(960.0, "en-US", "950 m"),
                arrayOf(974.0, "en-US", "950 m"),
                // A value that rounds to 1000 m is shown in kilometers, never as "1,000 m".
                arrayOf(975.0, "en-US", "1 km"),
                arrayOf(994.0, "en-US", "1 km"),
                arrayOf(994.0, "pt-BR", "1 km"),
                arrayOf(995.0, "en-US", "1 km"),
                arrayOf(996.0, "en-US", "1 km"),
                // Kilometers follow the locale, with one decimal below 100 km and none above.
                arrayOf(13_840.0, "en-US", "13.8 km"),
                arrayOf(13_840.0, "pt-BR", "13,8 km"),
                arrayOf(99_960.0, "en-US", "100 km"),
                arrayOf(250_400.0, "en-US", "250 km"),
                // Values the GPS or the core should never send, which must not crash the screen.
                arrayOf(-5.0, "en-US", "0 m"),
                arrayOf(Double.NaN, "en-US", "0 m"),
                arrayOf(Double.POSITIVE_INFINITY, "en-US", "0 m"),
                arrayOf(Double.NEGATIVE_INFINITY, "en-US", "0 m"),
            )
    }
}

class RoundDistanceTest {
    @Test
    fun distancesThatReadTheSameShareAValue() {
        assertEquals(roundDistance(612.0), roundDistance(620.0))
    }

    @Test
    fun distancesThatReadDifferentlyDoNot() {
        assert(roundDistance(612.0) != roundDistance(680.0))
    }

    @Test
    fun aHugeDistanceDoesNotOverflow() {
        assertEquals(100_000_000, roundDistance(Double.MAX_VALUE))
        assertEquals(50_000_000, roundDistance(50_000_000.0))
    }
}
