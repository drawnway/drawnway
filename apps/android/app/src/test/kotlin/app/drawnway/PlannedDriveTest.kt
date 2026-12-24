package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannedDriveTest {
    private val masp = Point(-23.5614, -46.6559)
    private val hour = 3_600_000L

    private fun plan(
        id: String,
        time: Long,
        arrive: Boolean = true,
    ) = PlannedDrive(id, "Museum", time, arrive, driveSeconds = 1_800, point = masp)

    @Test
    fun theTimeToLeaveIsTheArrivalLessTheDrive() {
        assertEquals(10 * hour - hour / 2, plan("a", 10 * hour).leaveAtMillis)
        assertEquals(10 * hour, plan("a", 10 * hour, arrive = false).leaveAtMillis)
        assertEquals(10 * hour - hour / 2 - NOTICE_LEAD_MS, plan("a", 10 * hour).noticeAtMillis)
    }

    @Test
    fun plansAreReadBackAndDamagedLinesAreLeftOut() {
        val plans = listOf(plan("a", 10 * hour), PlannedDrive("b", "Loop\twith\ttabs", 20 * hour, false, 0, routeId = "r1"))
        val read = decodePlans(encodePlans(plans) + "not a plan\n\n")
        assertEquals(listOf(plans[0], plans[1].copy(title = "Loopwithtabs")), read)
        assertTrue(decodePlans("").isEmpty())
        assertTrue(decodePlans(tabbed("c|x|true|10||||T")).isEmpty())
        assertTrue(decodePlans(tabbed("c|1|true|-1||||T")).isEmpty())
        assertNull(decodePlans(tabbed("c|1|true|1|91|0||T")).single().point)
    }

    @Test
    fun plansLongPastAreForgottenAndTheNextToLeaveComesFirst() {
        val day = 24 * hour
        val kept = currentPlans(listOf(plan("late", 9 * day), plan("old", day), plan("soon", 5 * day)), nowMillis = 4 * day)
        assertEquals(listOf("soon", "late"), kept.map { it.id })
    }

    @Test
    fun onlyEventsAtAPlaceStillToComeAreOffered() {
        val rows =
            listOf(
                EventRow("Later", "MASP", 30, allDay = false),
                EventRow("Past", "MASP", 5, allDay = false),
                EventRow("All day", "MASP", 20, allDay = true),
                EventRow("On line", "https://example.org/meet", 20, allDay = false),
                EventRow("No place", " ", 20, allDay = false),
                EventRow(null, " MASP ", 20, allDay = false),
            )
        assertEquals(listOf(CalendarEvent("", "MASP", 20), CalendarEvent("Later", "MASP", 30)), drivableEvents(rows, nowMillis = 10))
        assertTrue(drivableEvents(emptyList(), 0).isEmpty())
    }
}

/** A line of the file, with bars where it has tabs. */
private fun tabbed(line: String): String = line.replace('|', '\t')
