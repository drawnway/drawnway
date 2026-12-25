package app.drawnway

import app.drawnway.core.DriveState
import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Point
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
    fun `a write that fails is tried again and given up in the end`() =
        runTest {
            var tries = 0

            assertTrue(triedAgain { ++tries == 3 })
            assertEquals(3, tries)
            assertFalse(triedAgain { false })
        }
}
