package app.drawnway

import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    private fun recorder() =
        DriveRecorder(folder.root.resolve("last.csv"), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { wanted }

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
    fun aTripThatPassesItsStartAgainDoesNotTellOfItThen() {
        val lngs = listOf(0, 10, 0, 10, 30)
        val fixes = lngs.mapIndexed { index, at -> RecordedFix(index.toDouble(), Point(0.0, at * STEP), 5.0, null, null) }
        assertEquals(listOf(10, 10).map { it * STEP }, fixes.trimmed().map { it.point.lng })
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
