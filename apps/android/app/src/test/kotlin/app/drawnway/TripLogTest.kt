package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.ZoneOffset

class TripLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun trip(
        ended: Long,
        name: String? = "Loop",
    ) = TripEntry(endedAtMillis = ended, distanceM = 1_250.5, durationS = 300.0, arrived = true, name = name)

    @Test
    fun theNewestTripComesFirstAndSurvivesAReopen() {
        val file = File(folder.root, "trips.tsv")
        val log = TripLog(file)
        log.add(trip(1))
        assertEquals(listOf(trip(2, name = null), trip(1)), log.add(trip(2, name = null)))
        assertEquals(listOf(trip(2, name = null), trip(1)), TripLog(file).list())
    }

    @Test
    fun aNameCannotBreakTheLineItIsWrittenOn() {
        val log = TripLog(File(folder.root, "trips.tsv"))
        log.add(trip(1, name = "Home\tto\nwork"))
        assertEquals(listOf(trip(1, name = "Hometowork")), log.list())
    }

    @Test
    fun damagedLinesAreSkippedAndTheRestIsKept() {
        val file = File(folder.root, "trips.tsv")
        TripLog(file).add(trip(7))
        val damaged =
            listOf(
                "not a trip",
                listOf("12", "NaN", "3", "true", "x").joinToString("\t"),
                listOf("9", "-4", "3", "true", "x").joinToString("\t"),
            )
        file.appendText(damaged.joinToString("") { it + "\n" })
        assertEquals(listOf(trip(7)), TripLog(file).list())
    }

    @Test
    fun onlyTheLatestTripsAreKept() {
        val log = TripLog(File(folder.root, "trips.tsv"))
        repeat(205) { log.add(trip(it.toLong())) }
        val kept = log.list()
        assertEquals(200, kept.size)
        assertEquals(204L, kept.first().endedAtMillis)
        assertEquals(5L, kept.last().endedAtMillis)
    }

    @Test
    fun oneTripIsForgottenAndTheOthersStay() {
        val file = File(folder.root, "trips.tsv")
        val log = TripLog(file)
        for (ended in 1L..3L) log.add(trip(ended))
        assertEquals(listOf(trip(3), trip(1)), log.remove(2))
        assertEquals(listOf(trip(3), trip(1)), TripLog(file).list())
        assertEquals(listOf(trip(3), trip(1)), log.remove(9))
    }

    @Test
    fun clearingLeavesNothingBehind() {
        val file = File(folder.root, "trips.tsv")
        val log = TripLog(file)
        log.add(trip(1))
        assertTrue(log.clear().isEmpty())
        assertTrue(TripLog(file).list().isEmpty())
    }

    @Test
    fun clearingAlsoRemovesTheCopyAFailedWriteLeftBehind() {
        val file = File(folder.root, "trips.tsv")
        val log = TripLog(file)
        // Adding a trip uses that name and moves it away, so the leftover is made after it.
        log.add(trip(1))
        val left = File(folder.root, "trips.tsv.new").apply { writeText(listOf(1, 1250.5, 300.0, true, "Home").joinToString("\t")) }
        assertTrue(left.exists())
        assertTrue(log.clear().isEmpty())
        assertFalse(left.exists())
    }

    @Test
    fun aHistoryThatCannotBeReadIsNotWrittenOver() {
        // A folder where the file should be cannot be read as one.
        val file = File(folder.root, "trips.tsv").apply { mkdir() }
        val log = TripLog(file)
        assertThrows(IOException::class.java) { log.add(trip(1)) }
        assertTrue(file.isDirectory)
        assertFalse(File(folder.root, "trips.tsv.new").exists())
    }

    @Test
    fun theHistoryIsExportedAsATableThatNoSpreadsheetReadsAsAFormula() {
        val q = '"'
        val trips =
            listOf(
                TripEntry(
                    endedAtMillis = 1_800_000_000_000,
                    distanceM = 12_345.0,
                    durationS = 930.0,
                    arrived = true,
                    name = "Coast ${q}old$q road",
                ),
                TripEntry(endedAtMillis = 1_799_000_000_000, distanceM = 800.0, durationS = 90.0, arrived = false, name = "=SUM(A1)"),
                TripEntry(endedAtMillis = 1_798_000_000_000, distanceM = 800.0, durationS = 90.0, arrived = false, name = null),
            )
        val lines = tripsCsv(trips, ZoneOffset.UTC).trim().lines()
        assertEquals("ended,distance_km,duration_min,arrived,route", lines[0])
        assertEquals("2027-01-15T08:00:00Z,12.35,15.5,yes,${q}Coast $q${q}old$q$q road$q", lines[1])
        // A name that starts like a formula is made plain text, and a trip with no name has none.
        assertTrue(lines[2], lines[2].endsWith(",no,$q'=SUM(A1)$q"))
        assertTrue(lines[3], lines[3].endsWith(",no,$q$q"))
        assertEquals(1, tripsCsv(emptyList(), ZoneOffset.UTC).trim().lines().size)
    }

    @Test
    fun eachExportOfTheHistoryIsAFileOfItsOwnThatIsNeverWrittenOver() {
        val cache = folder.newFolder("cache")
        val first = sharedTripsFile(cache)
        val second = sharedTripsFile(cache)
        // Two exports, two folders right under the shared copies, which are cleared by age.
        assertFalse(first == second)
        assertEquals(File(cache, "shared"), first.parentFile?.parentFile)
        assertEquals(SHARED_TRIPS_NAME, first.name)

        writeNew(first, "one")
        writeNew(second, "two")
        // The app handed the first file still reads what it was sent.
        assertEquals("one", first.readText())
        // A file handed out is not written again: whoever holds it would read the new text.
        assertThrows(IOException::class.java) { writeNew(first, "three") }
        assertEquals("one", first.readText())
    }

    @Test
    fun clearingTheHistoryLeavesNoCopyOfItToBeServed() {
        val cache = folder.newFolder("cache")
        val first = sharedTripsFile(cache)
        val second = sharedTripsFile(cache)
        writeNew(first, "one")
        writeNew(second, "two")
        // A route shared from the library sits beside them and is not a copy of the history.
        val route = File(cache, "shared/abc.gpx").apply { writeText("route") }

        forgetSharedTrips(cache)
        assertFalse(first.exists() || second.exists())
        assertFalse(first.parentFile?.exists() == true)
        assertEquals("route", route.readText())
        // With nothing ever exported there is nothing to remove, and nothing fails.
        forgetSharedTrips(folder.newFolder("empty"))
    }

    @Test
    fun theTripsOfABackupJoinThoseHereOnceEach() {
        val log = TripLog(File(folder.root, "trips.tsv"))
        log.add(trip(5, name = "Here"))
        val merged = log.merge(decodeTrips(encodeTrips(listOf(trip(9), trip(5, name = "There"), trip(1)))))
        assertEquals(listOf(trip(9), trip(5, name = "Here"), trip(1)), merged)
        assertEquals(merged, log.list())
    }
}
