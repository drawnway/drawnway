package app.drawnway

import app.drawnway.core.DriveState
import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Point
import app.drawnway.ui.ownAlertDetail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Marks near the MASP, on Avenida Paulista. */
private val MARKS =
    listOf(
        OwnAlert(1uL, OwnAlertKind.HOLE, -23.5614, -46.6559, 90.0),
        OwnAlert(2uL, OwnAlertKind.BUMP, -23.5620, -46.6550, 180.0),
        OwnAlert(3uL, OwnAlertKind.CAMERA, -23.5630, -46.6540, 0.0),
    )

private val STANDING =
    DriveState(
        position = Point(-23.5614, -46.6559),
        bearingDeg = 90.0,
        speedKph = 0.0,
        remainingM = 1_000.0,
        timeLeftS = null,
        next = null,
        turnTowardDeg = null,
        speeding = false,
        camera = null,
        zone = null,
        ahead = null,
        offRoute = false,
        offRouteByM = null,
        confident = true,
        reroutes = false,
    )

private fun read(text: String) = readOwnAlerts(ByteArrayInputStream(text.encodeToByteArray()))

private fun gpx(waypoint: String) =
    """<?xml version="1.0"?><gpx xmlns="http://www.topografix.com/GPX/1/1" xmlns:dw="https://github.com/drawnway/drawnway/gpx">""" +
        "$waypoint</gpx>"

@OptIn(ExperimentalCoroutinesApi::class)
class OwnAlertsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `marks kept in the file come back as they were`() {
        val store = OwnAlertStore(File(folder.root, "own-alerts.tsv"))

        store.save(MARKS)

        assertEquals(MARKS, store.load())
    }

    @Test
    fun `a damaged line is left out`() {
        val file = File(folder.root, "own-alerts.tsv")
        val lines = listOf("1,hole,-23.5614,-46.6559,90.0", "2,hole,123,0,0", "rubbish")
        file.writeText(lines.joinToString("\n").replace(',', '\t'))

        assertEquals(MARKS.take(1), OwnAlertStore(file).load())
    }

    @Test
    fun `marks written as GPX are read back`() {
        val out = ByteArrayOutputStream()

        writeOwnAlerts(MARKS, out)

        assertEquals(MARKS.map { it.copy(id = 0uL) }, readOwnAlerts(ByteArrayInputStream(out.toByteArray())))
    }

    @Test
    fun `a file that is not one of marks is refused`() {
        val good = """<name>hole</name><extensions><dw:course>10</dw:course></extensions>"""

        assertNull(read("not xml"))
        assertNull(read(gpx("")))
        assertNull(read(gpx("""<wpt lat="95" lon="0">$good</wpt>""")))
        assertNull(read(gpx("""<wpt lat="0" lon="0"><name>hole</name></wpt>""")))
        assertNull(read("""<!DOCTYPE gpx [<!ENTITY a "a">]>""" + gpx("""<wpt lat="0" lon="0">$good</wpt>""")))
        assertNull(read(gpx("""<wpt lat="0" lon="0">$good</wpt>""") + " ".repeat(1 shl 20)))
    }

    @Test
    fun `marks added again are not held twice and new ones get their own ids`() {
        val more = listOf(MARKS[0].copy(id = 0uL), OwnAlert(0uL, OwnAlertKind.HOLE, -23.57, -46.65, 90.0))

        val all = added(MARKS, more)

        assertEquals(listOf(1uL, 2uL, 3uL, 4uL), all.map { it.id })
    }

    @Test
    fun `a chosen mark is told and one tap takes it back`() =
        runTest {
            val state = MutableStateFlow(UiState())
            val store = OwnAlertStore(File(folder.root, "own-alerts.tsv"))
            val marks = OwnAlerts(store, this, StandardTestDispatcher(testScheduler), state) { STANDING }

            marks.actions.begin()
            marks.actions.choose(OwnAlertKind.BUMP)

            assertEquals(OwnAlertKind.BUMP, state.value.freshMark?.kind)
            marks.actions.undo()
            assertEquals(emptyList<OwnAlert>(), state.value.ownAlerts)
            assertNull(state.value.freshMark)
        }

    @Test
    fun `a mark made after one with no place takes its note away`() =
        runTest {
            val state = MutableStateFlow(UiState())
            val store = OwnAlertStore(File(folder.root, "own-alerts.tsv"))
            var here: DriveState? = null
            val marks = OwnAlerts(store, backgroundScope, StandardTestDispatcher(testScheduler), state) { here }

            marks.actions.begin()
            assertEquals(Note.NoPlaceToMark, state.value.note)
            here = STANDING
            marks.actions.begin()

            assertNull(state.value.note)
        }

    @Test
    fun `a mark nobody took back stays and is no longer told`() =
        runTest {
            val state = MutableStateFlow(UiState())
            val store = OwnAlertStore(File(folder.root, "own-alerts.tsv"))
            val marks = OwnAlerts(store, this, StandardTestDispatcher(testScheduler), state) { STANDING }

            marks.actions.begin()
            advanceTimeBy(OWN_ALERT_CHOICE_MS + 1)
            assertEquals(OwnAlertKind.HOLE, state.value.freshMark?.kind)
            advanceTimeBy(OWN_ALERT_UNDO_MS + 1)

            assertEquals(1, state.value.ownAlerts.size)
            assertNull(state.value.freshMark)
        }

    @Test
    fun `the street and the day are kept in the file, after the lines an older version reads`() {
        val file = File(folder.root, "own-alerts.tsv")
        val marks = listOf(MARKS[0].labelled("Example Street", 20_000), MARKS[1].labelled(null, 20_001), MARKS[2])

        OwnAlertStore(file).save(marks)

        assertEquals(marks, OwnAlertStore(file).load())
        // An older version takes the lines of five fields and no other.
        assertEquals(listOf(5, 5, 5, 4, 4), file.readLines().map { it.split('\t').size })
    }

    @Test
    fun `the street and the day go to GPX and back`() {
        val marks = listOf(MARKS[0].labelled("Park & <Ride>", 20_000), MARKS[1])
        val out = ByteArrayOutputStream()

        writeOwnAlerts(marks, out)

        assertEquals(marks.map { it.copy(id = 0uL) }, readOwnAlerts(ByteArrayInputStream(out.toByteArray())))
    }

    @Test
    fun `a street from outside is one bounded line`() {
        assertEquals("Example Street", cleanStreet(" Example\t\n\u202E Street "))
        assertEquals(60, cleanStreet("a".repeat(200))?.length)
        assertNull(cleanStreet(" \n "))
        assertNull(MARKS[0].labelled(null, Long.MAX_VALUE).madeDay)
    }

    @Test
    fun `a street or a day does not make another mark`() {
        val named = MARKS[0].copy(id = 0uL).labelled("Example Street", 20_000)

        assertEquals(MARKS.map { it.id }, added(MARKS, listOf(named)).map { it.id })
    }

    @Test
    fun `the most marks with the longest names are still read back from GPX`() {
        val street = "&".repeat(200)
        val first = MARKS.first().copy(courseDeg = 123.45678901234567)
        val most = List(2_000) { first.copy(id = it.toULong(), lat = -23.123456789012345 - it / 1e4).labelled(street, 99_999L) }
        val out = ByteArrayOutputStream()
        writeOwnAlerts(most, out)
        assertEquals(most.size, readOwnAlerts(ByteArrayInputStream(out.toByteArray()))?.size)
    }

    @Test
    fun `a mark there already takes the street and the day it lacks and keeps its own`() {
        val plain = MARKS.first().copy(id = 7uL)
        val told = plain.copy(id = 1uL, street = "Main Street", madeDay = 20_000L)
        assertEquals(listOf(told.copy(id = 7uL)), added(listOf(plain), listOf(told)))
        val other = told.copy(street = "Side Road", madeDay = 1L)
        assertEquals(listOf(told), added(listOf(told), listOf(other)))
    }

    @Test
    fun `a new mark keeps the day and a street read where it was made`() =
        runTest {
            val state = MutableStateFlow(UiState())
            val store = OwnAlertStore(File(folder.root, "own-alerts.tsv"))
            val marks = OwnAlerts(store, this, StandardTestDispatcher(testScheduler), state, today = { 20_000 }) { STANDING }

            marks.actions.onRoad("Example Street", STANDING.position)
            marks.actions.begin()
            marks.actions.onRoad("Next Street", STANDING.position)
            marks.actions.choose(OwnAlertKind.BUMP)

            assertEquals("Example Street", state.value.freshMark?.street)
            assertEquals(20_000L, state.value.freshMark?.madeDay)
            marks.actions.undo()
        }

    @Test
    fun `a street read far from the mark is not its street`() =
        runTest {
            val state = MutableStateFlow(UiState())
            val store = OwnAlertStore(File(folder.root, "own-alerts.tsv"))
            val marks = OwnAlerts(store, this, StandardTestDispatcher(testScheduler), state) { STANDING }

            marks.actions.onRoad("Example Street", Point(STANDING.position.lat + 0.01, STANDING.position.lng))
            marks.actions.begin()
            marks.actions.choose(OwnAlertKind.HOLE)

            assertNull(state.value.freshMark?.street)
            marks.actions.undo()
        }

    @Test
    fun `the row says the street and the day, or the coordinates`() {
        val written = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.US)
        val day = written.format(LocalDate.ofEpochDay(20_000))

        assertEquals("Example Street · $day", ownAlertDetail(MARKS[0].labelled("Example Street", 20_000), Locale.US))
        assertEquals("-23.56140, -46.65590 · $day", ownAlertDetail(MARKS[0].labelled(null, 20_000), Locale.US))
        assertEquals("-23.56140, -46.65590", ownAlertDetail(MARKS[0], Locale.US))
    }

    @Test
    fun `a write that fails is tried again and given up in the end`() =
        runTest {
            var tries = 0

            assertTrue(triedAgain { ++tries == 3 })
            assertEquals(3, tries)
            assertFalse(triedAgain { false })
        }
}
