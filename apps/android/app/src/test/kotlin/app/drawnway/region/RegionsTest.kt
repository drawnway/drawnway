package app.drawnway.region

import androidx.work.WorkInfo
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFile
import app.drawnway.core.RegionFileKind
import app.drawnway.ui.bringLabel
import app.drawnway.ui.isAtHand
import app.drawnway.ui.nothingKept
import app.drawnway.ui.regionDay
import app.drawnway.ui.shapesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class RegionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun entry(
        id: String,
        country: String = "BR",
        made: String = "2026-12-22",
    ) = RegionEntry(id, country, id, made, listOf(file(RegionFileKind.ROADS, 200), file(RegionFileKind.MAP, 100)))

    private fun file(
        kind: RegionFileKind,
        bytes: Int,
    ) = RegionFile(kind, "x/${kind.fileName}", bytes.toULong(), bytes.toULong(), "0".repeat(64))

    private fun kept(
        id: String,
        made: String = "2026-12-22",
    ) = id to ReadyRegion(id, made, File("/nowhere", versionOf(entry(id, made = made))), 300)

    private fun rows(
        entries: List<RegionEntry>,
        ready: Map<String, ReadyRegion> = emptyMap(),
        jobs: Map<String, RegionJob> = emptyMap(),
        begun: Long = 0,
        here: String? = null,
    ) = rowsOf(entries, ready, jobs, { begun }, here)

    @Test
    fun theRegionAroundTheDriverIsFirstThenTheKeptOnes() {
        val entries = listOf(entry("us-ca", "US"), entry("br-rj"), entry("br-sp"), entry("es-md", "ES"))
        val ids = rows(entries, mapOf(kept("us-ca")), here = "es-md").map { it.entry.id }
        assertEquals(listOf("es-md", "us-ca", "br-rj", "br-sp"), ids)
    }

    @Test
    fun aWholeCountryIsWhatIsMissingOfIt() {
        val entries = listOf(entry("br-ac"), entry("br-rj"), entry("br-sp", made = "2027-01-03"), entry("br-to"), entry("us-ca", "US"))
        val jobs = mapOf("br-ac" to RegionJob(WorkInfo.State.ENQUEUED, null, null))
        val missing = rows(entries, mapOf(kept("br-rj"), kept("br-sp")), jobs).missing("BR").map { it.entry.id }
        // One is on its way, one is kept, and the one kept from an older day is brought again.
        assertEquals(listOf("br-sp", "br-to"), missing)
    }

    @Test
    fun onlyWhatConcernsTheDriverIsShownAtOnce() {
        val entries = listOf(entry("br-ac"), entry("br-rj"), entry("br-sp"), entry("br-to"))
        val jobs = mapOf("br-ac" to RegionJob(WorkInfo.State.ENQUEUED, null, null))
        val atHand = rows(entries, mapOf(kept("br-rj")), jobs, here = "br-sp").filter(RegionRow::isAtHand).map { it.entry.id }
        assertEquals(setOf("br-ac", "br-rj", "br-sp"), atHand.toSet())
    }

    @Test
    fun theMapShowsWhatIsKeptAndWhatIsChosen() {
        val square = listOf(Point(0.0, 0.0), Point(0.0, 1.0), Point(1.0, 1.0))
        val outlines = mapOf("br-rj" to listOf(square), "br-sp" to listOf(square, square))
        val shapes = shapesOf(outlines, rows(listOf(entry("br-rj"), entry("br-sp")), mapOf(kept("br-rj"))), chosen = "br-sp")
        assertEquals(listOf(3, 1, 2), listOf(shapes.all, shapes.kept, shapes.chosen).map { it.size })
        assertTrue(shapesOf(outlines, emptyList(), chosen = null).chosen.isEmpty())
    }

    @Test
    fun aRegionSaysHowItStands() {
        fun status(
            ready: Map<String, ReadyRegion> = emptyMap(),
            job: RegionJob? = null,
            begun: Long = 0,
        ) = rows(listOf(entry("br-sp")), ready, job?.let { mapOf("br-sp" to it) }.orEmpty(), begun).single().status
        assertEquals(RegionStatus.Absent, status())
        assertEquals(RegionStatus.Paused(50), status(begun = 50))
        assertEquals(RegionStatus.Ready, status(mapOf(kept("br-sp"))))
        assertEquals(RegionStatus.Getting(80), status(job = RegionJob(WorkInfo.State.RUNNING, 80, null), begun = 50))
        assertEquals(RegionStatus.Waiting(forWifi = true), status(job = RegionJob(WorkInfo.State.ENQUEUED, null, null, onlyWifi = true)))
        // The system runs it, and it waits for the region before it.
        assertEquals(RegionStatus.Waiting(), status(job = RegionJob(WorkInfo.State.RUNNING, null, null), begun = 50))
        val failed = RegionJob(WorkInfo.State.FAILED, 0, RegionProblem.NoSpace)
        assertEquals(RegionStatus.Failed(RegionProblem.NoSpace), status(job = failed))
        // A map that could not be added to a region that serves says why.
        assertEquals(RegionStatus.Failed(RegionProblem.NoSpace), status(mapOf(kept("br-sp")), failed))
    }

    @Test
    fun aRegionKeptIsAMapOnTheDevice() {
        val entries = listOf(entry("br-sp"), entry("br-rj"))
        assertTrue(nothingKept(emptyList(), rows(entries)))
        assertFalse(nothingKept(emptyList(), rows(entries, mapOf(kept("br-sp")))))
    }

    @Test
    fun aNewerRegionIsOfferedOverTheOneKept() {
        val row = rows(listOf(entry("br-sp", made = "2027-01-20")), mapOf(kept("br-sp"))).single()
        assertTrue(row.outdated)
        assertEquals(RegionStatus.Absent, row.status)
        assertEquals(R.string.region_update, bringLabel(row, withMap = true))
        // The roads it follows today are still the old ones.
        assertEquals("2026-12-22", row.made)
        assertEquals("2027-01-20", rows(listOf(entry("br-sp", made = "2027-01-20"))).single().made)
    }

    @Test
    fun aRegionKeptWithoutItsMapOffersIt() {
        val row = rows(listOf(entry("br-sp")), mapOf(kept("br-sp"))).single()
        assertTrue(row.withoutMap)
        assertEquals(R.string.region_add_map, bringLabel(row, withMap = true))
        assertNull(bringLabel(row, withMap = false))
    }

    @Test
    fun aRegionPublishedNoMoreCanStillBeDeleted() {
        val row =
            rows(
                listOf(entry("br-sp")),
                mapOf("great-britain" to ReadyRegion("great-britain", "2026-12-22", File("/nowhere"), 300, "GB", "Great Britain")),
            ).first()
        assertEquals("GB" to "Great Britain", row.entry.country to row.entry.name)
        assertEquals(RegionStatus.Ready, row.status)
        assertEquals(300L, row.keptBytes)
    }

    @Test
    fun theDayOfTheDataIsWrittenAsTheLanguageDoes() {
        assertEquals("Dec 23, 2026", regionDay("2026-12-23", Locale.US))
        assertEquals("2026-13-99", regionDay("2026-13-99", Locale.US))
    }

    @Test
    fun theMapCanBeLeftOut() {
        assertEquals(300L, entry("br-sp").wanted(true).downloadBytes())
        assertEquals(200L, entry("br-sp").wanted(false).downloadBytes())
    }

    @Test
    fun oneBroughtBeforeItWasPublishedAgainTheSameDayIsOutdated() {
        val before = ReadyRegion("br-sp", "2026-12-22", File("/nowhere", "2026-12-22-ffffffff"), 300)
        val row = rows(listOf(entry("br-sp")), mapOf("br-sp" to before)).single()
        assertTrue(row.outdated)
        assertEquals(300L, row.keptBytes)
    }

    @Test
    fun onlyAKeptRegionPublishedAgainIsUpdatedAndWithItsMapIfItHadOne() {
        val published = listOf(entry("br-sp", made = "2027-01-05"), entry("br-rj"), entry("br-mg", made = "2027-01-05"))
        val made = folder.newFolder("map")
        File(made, RegionFileKind.MAP.fileName).writeText("tiles")
        val withMap = ReadyRegion("br-sp", "2026-12-22", made, 300)

        val updates = updatesFor(published, listOf(withMap, kept("br-rj").second, kept("us-ca").second))

        assertEquals(listOf(RegionUpdate("br-sp", withMap = true)), updates)
        assertEquals(listOf(RegionUpdate("br-mg", withMap = false)), updatesFor(published, listOf(kept("br-mg").second)))
    }

    @Test
    fun aRegionPublishedNoMoreIsLeftAsItIs() {
        val unlisted = entry("br-sp", made = "2027-01-05").copy(files = emptyList())
        assertEquals(emptyList<RegionUpdate>(), updatesFor(listOf(unlisted), listOf(kept("br-sp").second)))
    }
}
