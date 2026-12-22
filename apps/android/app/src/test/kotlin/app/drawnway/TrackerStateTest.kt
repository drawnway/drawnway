package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

class TrackerStateTest {
    private val car = TrackerDevice(3, "Car")
    private val seen = Sighting(Point(48.8584, 2.2945), seenAtMs = 1_000)

    @Test
    fun onlyHttpsIsTakenForTheServer() {
        assertEquals("https://tracker.example/", trackerAddress(" tracker.example ").toString())
        assertEquals("https://tracker.example/traccar", trackerAddress("https://tracker.example/traccar").toString())
        val refused =
            listOf(
                "",
                "http://tracker.example",
                "HTTP://tracker.example",
                "ftp://tracker.example",
                "https://user:secret@tracker.example",
                "https://tracker.example/?token=x",
                "https://tracker.example/#x",
                "two words",
                "tracker.example/" + "a".repeat(3_000),
            )
        for (typed in refused) assertNull(typed, trackerAddress(typed))
    }

    @Test
    fun aTokenThatCannotBeAHeaderIsRefused() {
        assertEquals("abc.DEF-_=", trackerToken(" abc.DEF-_= \n"))
        for (typed in listOf("", "  ", "a b", "a\nb", "chave-é", "x".repeat(5_000))) assertNull(trackerToken(typed))
    }

    @Test
    fun theAgeIsWrittenInItsLargestUnit() {
        val age = { elapsed: Long -> sightingAge(seenAtMs = DAY, nowMs = DAY + elapsed) }
        assertEquals(SightingAge.Now, age(MINUTE - 1))
        // A tracker clock ahead of the phone.
        assertEquals(SightingAge.Now, age(-HOUR))
        assertEquals(SightingAge.Minutes(59), age(HOUR - 1))
        assertEquals(SightingAge.Hours(23), age(DAY - 1))
        assertEquals(SightingAge.Days(1), age(DAY))
    }

    @Test
    fun aCheckStartsTheSetupAnew() {
        val before = TrackerState(server = "a", device = car, car = seen, busy = true)
        val after = before.listed("b", listOf(car))
        assertEquals(TrackerState(server = "b", devices = listOf(car)), after)
        assertFalse(after.ready)
        assertTrue(after.picked(car).ready)
    }

    @Test
    fun aFailureKeepsWhatWasSeenBefore() {
        val failed =
            TrackerState(car = seen)
                .asking()
                .failed(TrackerProblem.Unreachable)
        assertEquals(seen, failed.car)
        assertFalse(failed.busy)
        assertNull(failed.dismissed().car)
    }
}
