package app.drawnway

import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

private const val ROUNDS = 3_000

/** What breaks a reader of tables and numbers more often than a random byte does. */
private val PIECES =
    listOf("\t", "\n", "\t\t", "-1", "NaN", "1e999", "99999999999999999999", "\u0000", "\uFFFF", "<", "<!DOCTYPE x>", "true", " ")
        .map(String::toByteArray)

/** A backup comes from a file or a server: whatever is in it, it is read or refused, and nothing else is thrown. */
class DamagedBackupTest {
    private val whole: ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                BackupWriter(out).use {
                    it.settings(Preferences(profileName = "Ana", breakAfterMin = 90).toValues())
                    it.names(mapOf(0 to "Coast road"))
                    it.folders(mapOf(0 to InFolder("Coast", 2)))
                    it.places(listOf(PlacePin(Point(-17.7134, 178.065), "Well", "a1")), mapOf(PlaceMark.Home to "a1"))
                    it.trips(listOf(TripEntry(9L, 1200.0, 300.0, true, "Coast road")))
                    it.refused("a list")
                    it.ownAlerts(listOf(OwnAlert(1uL, OwnAlertKind.HOLE, 48.8584, 2.2945, 90.0, "Quay", 20_000L)))
                    it.route(0, "way".toByteArray())
                    it.plans(listOf(PlannedDrive("p", "Coast", timeMillis = 5_000, arrive = false, driveSeconds = 60, routeId = "0")))
                    val kept = KeptAsDrawn(7, listOf(KeptAsDrawn.Kept(ProblemKind.NO_ROAD, null, 10.0, 20.0)), rules = "way 1")
                    it.answers(listOf(RouteAnswers(0, reversed = true, kept)))
                    it.voice("one") { voice -> voice.write(ByteArray(500)) }
                }
            }.toByteArray()

    private val entries: List<Pair<String, ByteArray>> =
        ZipInputStream(ByteArrayInputStream(whole)).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name to zip.readBytes() }.toList()
        }

    private fun damaged(
        bytes: ByteArray,
        dice: Random,
    ): ByteArray {
        var found = bytes
        repeat(dice.nextInt(1, 5)) {
            val at = dice.nextInt(found.size + 1)
            val until = dice.nextInt(at, found.size + 1)
            found =
                when (dice.nextInt(4)) {
                    0 -> found.copyOf(at)
                    1 -> found.copyOf(at) + found.drop(until)
                    2 -> found.copyOf(at) + PIECES.random(dice) + found.drop(at)
                    else -> found.copyOf().also { if (at < it.size) it[at] = dice.nextInt().toByte() }
                }
        }
        return found
    }

    /** The backup with one entry damaged before it is packed, so that its reader gets to see it. */
    private fun withDamagedEntry(dice: Random): ByteArray {
        val out = ByteArrayOutputStream()
        val hurt = dice.nextInt(entries.size)
        ZipOutputStream(out).use { zip ->
            entries.forEachIndexed { index, (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(if (index == hurt) damaged(bytes, dice) else bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** How many items were read before the end, or before the backup was refused. */
    private fun read(bytes: ByteArray): Int {
        var items = 0
        try {
            BackupReader(ByteArrayInputStream(bytes)).use { reader ->
                while (true) {
                    when (val item = reader.next() ?: break) {
                        is BackupItem.Settings -> preferencesOf(item.values)
                        is BackupItem.Voice -> item.archive.readBytes()
                        else -> Unit
                    }
                    items++
                }
            }
        } catch (expected: IOException) {
            // The one refusal the app knows how to tell of.
            return items
        }
        return items
    }

    private fun check(make: (Random) -> ByteArray): List<Int> =
        List(ROUNDS) { round ->
            val bytes = make(Random(round))
            runCatching { read(bytes) }.getOrElse { throw AssertionError("round $round", it) }
        }

    @Test
    fun aBackupWithADamagedEntryIsReadOrRefused() {
        val all = read(whole)
        assertEquals(9, all)
        val read = check(::withDamagedEntry)
        assertTrue("some are still read to the end", read.count { it >= all - 1 } > ROUNDS / 2)
    }

    @Test
    fun aDamagedFileIsReadOrRefused() {
        val read = check { damaged(whole, it) }
        assertTrue("some are refused half way", read.any { it in 1..<read(whole) })
    }
}
