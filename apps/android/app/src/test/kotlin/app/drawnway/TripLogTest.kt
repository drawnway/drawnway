package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
    fun clearingLeavesNothingBehind() {
        val file = File(folder.root, "trips.tsv")
        val log = TripLog(file)
        log.add(trip(1))
        assertTrue(log.clear().isEmpty())
        assertTrue(TripLog(file).list().isEmpty())
    }
}
