package app.drawnway

import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** About a hundred meters. */
private const val STEP = 0.0009

class DriveRecorderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var wanted = true

    private fun recorder(most: Int = 1_000) =
        DriveRecorder(folder.root.resolve("last.csv"), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, most) { wanted }

    private fun fix(index: Int) =
        LocationFix(
            lat = 0.0,
            lng = index * STEP,
            accuracyM = 5.0,
            speedMps = 10.0,
            bearingDeg = null,
            timeMs = (90_000 + index * 1_000).toULong(),
        )

    @Test
    fun theEndsOfATripAndItsTimeAreNotShared() =
        runBlocking {
            val recorder = recorder()
            for (index in 0..20) recorder.saw(fix(index), during = 1)
            val left = recorder.actions.read()
            assertEquals((5..15).map { it * STEP }, left.map { it.point.lng }.map { Math.round(it / STEP) * STEP })
            assertEquals(0.0, left.first().seconds, 0.0)
            assertEquals("0.0,0.000000,0.004500,5.0,10.0,", left.sharedText().lines()[1])
        }

    @Test
    fun theTrueEndOfADriveLongerThanTheFileIsCutOffToo() =
        runBlocking {
            val recorder = recorder(most = 41)
            // Past the place it ends at, on for 2 km, and back to it once the file is full.
            for (index in (0..40) + (39 downTo 20)) recorder.saw(fix(index), during = 1)
            val left = recorder.actions.read().map { Math.round(it.point.lng / STEP) }
            assertEquals((5L..15L) + (25L..40L), left)
            recorder.actions.delete()
            assertEquals(
                emptyList<String>(),
                folder.root
                    .list()
                    .orEmpty()
                    .toList(),
            )
        }

    @Test
    fun aTripThatPassesItsStartAgainDoesNotTellOfItThen() {
        val lngs = listOf(0, 10, 0, 10, 30)
        val fixes = lngs.mapIndexed { index, at -> RecordedFix(index.toDouble(), Point(0.0, at * STEP), 5.0, null, null) }
        assertEquals(listOf(10, 10).map { it * STEP }, fixes.trimmed().map { it.point.lng })
    }

    @Test
    fun aFirstPositionThatWasFarOffDoesNotUncoverTheStart() {
        val far = RecordedFix(0.0, Point(0.0, 90 * STEP), 900.0, null, null)
        val drive = (0..20).map { RecordedFix(it + 1.0, Point(0.0, it * STEP), 5.0, null, null) }
        assertEquals((5..15).map { it * STEP }, (listOf(far) + drive + far).trimmed().map { it.point.lng })
        assertEquals(emptyList<RecordedFix>(), listOf(far, far).trimmed())
    }

    @Test
    fun turningTheDeveloperOptionsOffDeletesTheRecordingAndStartingTheAppDoesNot() =
        runBlocking {
            val recorder = recorder()
            val file = folder.root.resolve("last.csv")
            recorder.saw(fix(1), during = 1)
            recorder.deleteOnceOff(flowOf(false, true))
            assertTrue(file.exists())
            recorder.deleteOnceOff(flowOf(false, true, false))
            assertFalse(file.exists())
        }

    @Test
    fun nothingIsRecordedUnlessAskedAndOnlyTheLastTripIsKept() =
        runBlocking {
            wanted = false
            val recorder = recorder()
            recorder.saw(fix(1), during = 1)
            assertFalse(folder.root.resolve("last.csv").exists())
            wanted = true
            recorder.saw(fix(1), during = 1)
            recorder.saw(fix(2), during = 2)
            assertEquals(
                1,
                folder.root
                    .resolve("last.csv")
                    .readLines()
                    .size,
            )
            assertEquals(emptyList<RecordedFix>(), recorder.actions.read())
            recorder.actions.delete()
            assertFalse(folder.root.resolve("last.csv").exists())
        }

    @Test
    fun aLineCutShortIsPassedOver() {
        assertEquals(null, recordedFrom("1.0,2.0,3."))
        assertEquals(null, recordedFrom(""))
        assertEquals(Point(2.0, 3.0), recordedFrom("1.0,2.0,3.0,5.0,,")?.point)
    }

    @Test
    fun theDeveloperChoicesAreKeptHereButNotTakenFromABackup() {
        val on = Preferences(developer = Developer(on = true, matcher = true, records = true))
        assertEquals(on, preferencesOf(on.toValues()))
        assertTrue(on.developer.recordsDrives)
        assertFalse(on.developer.copy(on = false).recordsDrives)
        assertEquals(Developer(), restoredOver(Preferences(), on.toValues()).developer)
    }
}
