package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupTest {
    private fun backup(write: BackupWriter.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        BackupWriter(out).use(write)
        return out.toByteArray()
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun items(bytes: ByteArray): List<BackupItem> =
        BackupReader(ByteArrayInputStream(bytes)).use { reader -> generateSequence { reader.next() }.toList() }

    @Test
    fun aBackupGivesBackTheChoicesAndEachRouteUnderItsName() {
        val profile =
            Preferences(
                profileName = "Ana",
                theme = ThemeChoice.Dark,
                speedAlertKph = 90,
                muted = true,
                speedMarginKph = 10,
                breakAfterMin = null,
                buildings = true,
                vibrate = false,
                volume = VoiceVolume.Quiet,
                northUp = true,
                zoom = MapZoom.Far,
            )
        val bytes =
            backup {
                settings(profile.toValues())
                names(mapOf(0 to "Coast road"))
                route(0, "first".toByteArray())
                route(1, "second".toByteArray())
            }
        val items = items(bytes)
        assertEquals(profile, preferencesOf((items[0] as BackupItem.Settings).values))
        val routes = items.drop(1).map { it as BackupItem.Route }
        assertEquals(listOf("Coast road", null), routes.map { it.name })
        assertArrayEquals("second".toByteArray(), routes[1].bytes)
    }

    @Test
    fun aBackupGivesBackTheSavedPlaces() {
        val well = PlacePin(Point(-17.7134, 178.065), "Well", "a1")
        val read = items(backup { places(listOf(well, PlacePin(Point(1.0, 2.0)))) }).filterIsInstance<BackupItem.Places>()
        assertEquals(listOf(well), read.single().places)
        // Places that are not places are no item at all, so they do not count as restored.
        assertEquals(0, items(zip("places.tsv" to "not a place".toByteArray())).size)
    }

    @Test
    fun entriesTheAppDoesNotKnowAreSkippedAndPathsAreNeverFollowed() {
        val bytes = zip("../../escape" to "x".toByteArray(), "routes/../index.tsv" to "x".toByteArray(), "routes/7" to "kept".toByteArray())
        val items = items(bytes)
        assertEquals(1, items.size)
        assertArrayEquals("kept".toByteArray(), (items[0] as BackupItem.Route).bytes)
    }

    @Test
    fun aBackupFromANewerVersionIsRefused() {
        val bytes = zip("settings.tsv" to "$KEY_VERSION\t${SETTINGS_VERSION + 1}".toByteArray())
        assertThrows(IOException::class.java) { items(bytes) }
    }

    @Test
    fun aRouteLargerThanAnyRouteFileIsRefused() {
        val bytes = zip("routes/0" to ByteArray(MAX_ROUTE_BYTES + 1))
        assertThrows(IOException::class.java) { items(bytes) }
    }

    @Test
    fun anEntryTheAppDoesNotKnowCannotUnpackWithoutALimit() {
        val bytes = zip("padding.bin" to ByteArray(MAX_ROUTE_BYTES + 1), "routes/0" to "kept".toByteArray())
        assertThrows(IOException::class.java) { items(bytes) }
    }

    @Test
    fun aBackupWithMoreEntriesThanRoutesFitIsRefused() {
        val entries = Array(BACKUP_MAX_ROUTES + 17) { "extra/$it" to ByteArray(0) }
        assertThrows(IOException::class.java) { items(zip(*entries)) }
    }

    @Test
    fun choicesWithoutAVersionAreDamagedAndNotRestoredAsDefaults() {
        for (damaged in listOf("", "theme\tDark", "$KEY_VERSION\tnot a number")) {
            assertThrows(IOException::class.java) { items(zip("settings.tsv" to damaged.toByteArray())) }
        }
    }

    @Test
    fun aFileThatIsNotABackupHasNothingInIt() {
        assertEquals(emptyList<BackupItem>(), items("not a zip".toByteArray()))
    }

    @Test
    fun valuesFromAFileThatAreNotChoicesFallBackToTheDefaults() {
        val read =
            preferencesOf(mapOf("theme" to "Purple", "speed_alert_kph" to "900", "profile_name" to "  A\u0000na  ", "muted" to "yes"))
        assertEquals(Preferences(profileName = "Ana"), read)
        assertNull(read.speedAlertKph)
    }
}
