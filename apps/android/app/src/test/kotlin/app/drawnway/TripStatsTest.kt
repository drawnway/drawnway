package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.TripTotals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.time.ZoneOffset

class TripStatsTest {
    private val totals =
        TripTotals(
            distanceM = 12_500.0,
            durationS = 900.0,
            averageKph = 50.0,
            topKph = 80.0,
            overLimitS = 90.0,
            arrived = true,
            arrivedAt = Point(0.0, 0.0),
            wayDriven = false,
        )

    @Test
    fun aTripKeepsTheTimeOverTheSpeedAndThePriceOfItsDay() {
        val trip = tripEntryOf(totals, "Loop", Preferences(speedAlertKph = 60, tripCostPerKmMicros = 500_000), 7)
        assertEquals(TripEntry(7, 12_500.0, 900.0, true, "Loop", overLimitS = 90.0, costPerKmMicros = 500_000), trip)
        assertEquals(BigDecimal("6.25"), tripCost(trip))
        assertEquals(listOf(trip), decodeTrips(encodeTrips(listOf(trip))))
    }

    @Test
    fun withNoSpeedChosenAndNoPriceNothingIsMadeUp() {
        val trip = tripEntryOf(totals, null, Preferences(signWarning = false), 7)
        assertNull(trip.overLimitS)
        assertNull(tripCost(trip))
        assertNull(totalCost(listOf(trip)))
        assertNull(totalOverLimit(listOf(trip)))
        // Written as it was before these figures existed, and read back the same.
        assertEquals(tabbedLine("7|12500.0|900.0|true|"), encodeTrips(listOf(trip)))
        assertEquals(listOf(trip), decodeTrips(encodeTrips(listOf(trip))))
    }

    @Test
    fun theTimeOverTheSignsIsToldOnlyWhenThereWasSome() {
        assertEquals(90.0, tripEntryOf(totals, null, Preferences(), 7).overLimitS)
        assertNull(tripEntryOf(totals.copy(overLimitS = 0.0), null, Preferences(), 7).overLimitS)
        assertNull(tripEntryOf(totals, null, Preferences(roadLimits = false), 7).overLimitS)
    }

    @Test
    fun oneFigureAloneIsKeptAndALineCutShortIsLeftOut() {
        val priced = TripEntry(1, 1_000.0, 60.0, false, "A", costPerKmMicros = 250_000)
        assertEquals(listOf(priced), decodeTrips(encodeTrips(listOf(priced))))
        assertTrue(decodeTrips(tabbedLine("1|1000.0|60.0|false|A|3.0")).isEmpty())
        assertNull(decodeTrips(tabbedLine("1|1000.0|60.0|false|A|-1|-5")).single().costPerKmMicros)
    }

    @Test
    fun theSumsCountOnlyTheTripsThatHaveTheFigure() {
        val trips =
            listOf(
                TripEntry(1, 1_000.0, 60.0, true, null, overLimitS = 10.0, costPerKmMicros = 1_000_000),
                TripEntry(2, 2_000.0, 60.0, true, null, costPerKmMicros = 2_000_000),
                TripEntry(3, 9_000.0, 60.0, true, null),
            )
        assertEquals(BigDecimal("5.00"), totalCost(trips))
        assertEquals(10.0, totalOverLimit(trips))
    }

    @Test
    fun aPriceIsReadInTheUnitsOfTheDriver() {
        assertEquals(750_000L, costPerKmOf(" 0,75 ", UnitSystem.Metric))
        val perMile = requireNotNull(costPerKmOf("1.00", UnitSystem.Imperial))
        assertEquals(621_371L, perMile)
        assertEquals("1.00", costText(perMile, UnitSystem.Imperial))
        for (bad in listOf("", "0", "-1", "abc", "1e3", "1.2.3", "100000")) assertNull(bad, costPerKmOf(bad, UnitSystem.Metric))
    }

    @Test
    fun theTableGainsItsColumnsOnlyWhenATripHasThem() {
        val trip = TripEntry(1_800_000_000_000, 12_500.0, 900.0, true, null, overLimitS = 90.0, costPerKmMicros = 500_000)
        val lines = tripsCsv(listOf(trip), ZoneOffset.UTC).trim().lines()
        assertEquals("ended,distance_km,duration_min,arrived,route,over_limit_min,cost", lines[0])
        assertTrue(lines[1], lines[1].endsWith(",1.5,6.25"))
    }

    @Test
    fun aTableThatCannotBeWrittenSaysSo() {
        val written = ByteArrayOutputStream()
        assertTrue(writeCsv({ written }, "a,b\n"))
        assertEquals("a,b\n", written.toString())
        val said = mutableListOf<String>()
        assertFalse(writeCsv({ null }, "a", said::add))
        assertFalse(writeCsv({ throw IOException("gone") }, "a", said::add))
        assertFalse(writeCsv({ throw SecurityException("refused") }, "a", said::add))
        assertEquals(2, said.size)
    }
}

/** A line of the file, with bars where it has tabs. */
private fun tabbedLine(line: String): String = line.replace('|', '\t') + "\n"
