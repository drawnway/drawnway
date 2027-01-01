package app.drawnway.voice

import app.drawnway.ProviderInput
import app.drawnway.nav.readWave
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val MANIFEST =
    """{"format":1,"name":"Test voice","language":"pt-BR","author":"Someone","license":"CC0-1.0"}""".toByteArray()

private val WAVE = waveBytes(ShortArray(100) { it.toShort() }, 8_000)

private val OGG = "OggS".toByteArray() + ByteArray(25) + "vorbis".toByteArray() + ByteArray(10)

private val KNOWN = setOf("meters-300", "action-left", "action-keep-right", "announce-ahead-before")

private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        for ((name, content) in entries) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content)
            zip.closeEntry()
        }
    }
    return bytes.toByteArray()
}

class VoicePackStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder: File by lazy { File(temporary.root, "voices") }

    private fun store(limits: PackLimits = PackLimits()) = VoicePackStore(folder, { KNOWN }, limits)

    private fun import(
        zip: ByteArray,
        limits: PackLimits = PackLimits(),
    ) = store(limits).import(ByteArrayInputStream(zip))

    private fun refused(
        zip: ByteArray,
        limits: PackLimits = PackLimits(),
    ): PackProblem {
        val result = import(zip, limits)
        // Nothing of a refused pack stays, not even half unpacked.
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
        return (result as ImportResult.Refused).problem
    }

    @Test
    fun aGoodPackIsKeptWithTheClipsItHas() {
        val zip = zipOf("meters-300.wav" to WAVE, "action-left.ogg" to OGG, MANIFEST_NAME to MANIFEST)

        val pack = (import(zip) as ImportResult.Imported).pack

        assertEquals("Test voice", pack.manifest.name)
        assertEquals(2, pack.files.size)
        assertEquals(listOf(pack.id), store().list().map { it.id })
    }

    @Test
    fun aSentenceIsSaidByClipsOnlyWhenThePackHasEveryOne() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE, "action-left.wav" to WAVE)
        val pack = (import(zip) as ImportResult.Imported).pack

        assertEquals(listOf("meters-300.wav", "action-left.wav"), pack.filesFor(listOf("meters-300", "action-left"))?.map { it.name })
        assertNull(pack.filesFor(listOf("announce-ahead-before", "meters-300", "action-left")))
        assertNull(pack.filesFor(emptyList()))
    }

    @Test
    fun anOlderPackSaysTwoInstructionsWithoutTheWordBetweenThem() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "action-left.wav" to WAVE, "action-keep-right.wav" to WAVE)
        val pack = (import(zip) as ImportResult.Imported).pack

        val said = pack.filesFor(listOf("action-left", "announce-then-between", "action-keep-right"))

        assertEquals(listOf("action-left.wav", "action-keep-right.wav"), said?.map { it.name })
        assertNull(pack.filesFor(listOf("action-left", "announce-then-between", "action-right")))
    }

    @Test
    fun aPackWithoutTheSecondInstructionStillHasTheFirst() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "action-left.wav" to WAVE)
        val pack = (import(zip) as ImportResult.Imported).pack

        val part = pack.recordedFor(listOf("action-left", "announce-then-between", "action-right"))

        assertEquals(listOf("action-left.wav"), part?.files?.map { it.name })
        assertEquals(false, part?.whole)
        assertEquals(true, pack.recordedFor(listOf("action-left"))?.whole)
        assertNull(pack.recordedFor(listOf("action-right", "announce-then-between", "action-left")))
        assertNull(pack.recordedFor(listOf("action-right")))
    }

    @Test
    fun theSampleIsAWholeSentenceOrAFewClips() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE, "action-left.wav" to WAVE)
        val pack = (import(zip) as ImportResult.Imported).pack

        val sentences = listOf(listOf("feet-1000"), listOf("meters-300"))
        assertEquals(listOf("meters-300.wav"), pack.sampleFiles(sentences).map { it.name })
        assertEquals(listOf("action-left.wav", "meters-300.wav"), pack.sampleFiles(emptyList()).map { it.name })
    }

    @Test
    fun unknownClipsAndFilesThatAreNotAudioAreLeftOut() {
        val zip =
            zipOf(
                MANIFEST_NAME to MANIFEST,
                "meters-300.wav" to WAVE,
                "something-else.wav" to WAVE,
                "action-left.ogg" to "not audio at all, only text".toByteArray(),
                "announce-ahead-before.wav" to OGG,
            )

        val pack = (import(zip) as ImportResult.Imported).pack

        assertEquals(1, pack.files.size)
        assertEquals(setOf(MANIFEST_NAME, "meters-300.wav"), File(folder, pack.id).list().orEmpty().toSet())
    }

    @Test
    fun aNameThatLeavesItsFolderIsRefused() {
        for (name in listOf("../meters-300.wav", "clips/meters-300.wav", "..\\meters-300.wav", "Meters.wav", "run.sh")) {
            assertEquals(name, PackProblem.BadEntry, refused(zipOf(MANIFEST_NAME to MANIFEST, name to WAVE)))
        }
        assertFalse(File(temporary.root, "meters-300.wav").exists())
    }

    @Test
    fun oneClipInTwoFormatsIsRefused() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE, "meters-300.ogg" to OGG)

        assertEquals(PackProblem.BadEntry, refused(zip))
    }

    @Test
    fun anArchiveTooLargeIsRefused() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE)

        assertEquals(PackProblem.TooLarge, refused(zip, PackLimits(zipBytes = 100)))
    }

    @Test
    fun anArchiveWithTooManyEntriesIsRefused() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE, "action-left.wav" to WAVE)

        assertEquals(PackProblem.TooLarge, refused(zip, PackLimits(entries = 2)))
    }

    @Test
    fun anEntryThatUnpacksFarLargerThanItIsIsRefused() {
        // Zeros shrink to almost nothing, as in a zip bomb.
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to ByteArray(3_000_000))

        assertTrue(zip.size < 10_000)
        assertEquals(PackProblem.TooLarge, refused(zip))
    }

    @Test
    fun entriesThatUnpackTooLargeTogetherAreRefused() {
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to ByteArray(600), "action-left.wav" to ByteArray(600))

        assertEquals(PackProblem.TooLarge, refused(zip, PackLimits(totalBytes = 1_000)))
    }

    @Test
    fun whatIsNotAPackIsRefused() {
        assertEquals(PackProblem.NotAPack, refused("plain text".toByteArray()))
        assertEquals(PackProblem.NoManifest, refused(zipOf("meters-300.wav" to WAVE)))
        assertEquals(PackProblem.NoClips, refused(zipOf(MANIFEST_NAME to MANIFEST, "something-else.wav" to WAVE)))
    }

    @Test
    fun aBadManifestIsRefused() {
        val bad =
            listOf(
                "not json",
                """{"format":2,"name":"a","language":"en","author":"b","license":"c"}""",
                """{"format":"1","name":"a","language":"en","author":"b","license":"c"}""",
                """{"format":1,"language":"en","author":"b","license":"c"}""",
                """{"format":1,"name":"${"a".repeat(61)}","language":"en","author":"b","license":"c"}""",
                """{"format":1,"name":{"a":1},"language":"en","author":"b","license":"c"}""",
            )
        for (manifest in bad) {
            val zip = zipOf(MANIFEST_NAME to manifest.toByteArray(), "meters-300.wav" to WAVE)
            assertEquals(manifest, PackProblem.BadManifest, refused(zip))
        }
    }

    @Test
    fun aLanguageTheAppDoesNotSpeakIsRefused() {
        val manifest = """{"format":1,"name":"a","language":"fr","author":"b","license":"c"}""".toByteArray()

        assertEquals(PackProblem.UnsupportedLanguage, refused(zipOf(MANIFEST_NAME to manifest, "meters-300.wav" to WAVE)))
    }

    @Test
    fun aRecordedPackExportsToAnArchiveThatImports() {
        val clip = temporary.newFile("meters-300.wav").apply { writeBytes(WAVE) }
        val manifest = PackManifest("Mine \"quoted\"", "es", "Me", "Personal use", "https://example.org")
        val made = (store().create(manifest, listOf(clip)) as ImportResult.Imported).pack

        val zip = ByteArrayOutputStream()
        store().export(made, zip)
        val back = (import(zip.toByteArray()) as ImportResult.Imported).pack

        assertEquals(manifest, back.manifest)
        assertArrayEquals(WAVE, back.filesFor(listOf("meters-300"))?.single()?.readBytes())
    }

    /** The core counts letters this way, and writes packs this phone must read. */
    @Test
    fun aNameIsMeasuredInLettersAndNotInHowTheyAreStored() {
        val letter = "\uD842\uDFB7"
        assertEquals(letter.repeat(60), packText(letter.repeat(60), 60))
        assertNull(packText(letter.repeat(61), 60))
        assertEquals("a", packText(" \uDB40\uDC01a\u202E ", 60))
        assertNull(packText("\uDB40\uDC01", 60))
    }

    @Test
    fun anArchiveFetchedToAFileInstallsOnePackAndNothingElseStays() {
        val store = store()
        val archive = store.scratch()

        store.fetch(ByteArrayInputStream(zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE)), archive)
        assertEquals(emptyList<VoicePack>(), store.list())
        val pack = (archive.inputStream().use { store.import(it) } as ImportResult.Imported).pack
        archive.delete()

        assertEquals(listOf(pack.id), folder.list().orEmpty().toList())
    }

    @Test
    fun anArchiveTooLargeIsNotFetchedWholeAndIsStillRefused() {
        val store = store(PackLimits(zipBytes = 100))
        val archive = store.scratch()
        val zip = zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE)

        store.fetch(ByteArrayInputStream(zip), archive)

        assertEquals(101L, archive.length())
        val result = archive.inputStream().use { store.import(it) }
        assertEquals(PackProblem.TooLarge, (result as ImportResult.Refused).problem)
    }

    @Test
    fun aFetchNobodyWaitsForLeavesNoFile() {
        val store = store()
        val archive = store.scratch()
        val late = ProviderInput(ByteArrayInputStream(WAVE)) { false }

        assertThrows(IOException::class.java) { store.fetch(late, archive) }

        assertFalse(archive.exists())
    }

    @Test
    fun whatAStoppedImportLeftIsCleanedUp() {
        val left = store().scratch().apply { writeText("half") }

        store().cleanUp()

        assertFalse(left.exists())
    }

    @Test
    fun deletingAPackRemovesItAndNothingElse() {
        val pack = (import(zipOf(MANIFEST_NAME to MANIFEST, "meters-300.wav" to WAVE)) as ImportResult.Imported).pack
        val outside = temporary.newFile("kept")

        store().delete("..")
        assertTrue(outside.exists())
        store().delete(pack.id)
        assertEquals(emptyList<VoicePack>(), store().list())
    }

    @Test
    fun silenceIsCutFromARecordingAndItReadsBack() {
        val rate = 1_000
        val samples = ShortArray(3_000) { if (it in 1_000 until 2_000) 5_000 else 0 }

        val trimmed = trimSilence(samples, rate)

        assertEquals(1_000 + 2 * 120, trimmed.size)
        val wave = readWave(waveBytes(trimmed, rate))
        assertNotNull(wave)
        assertArrayEquals(trimmed, wave?.samples)
        assertEquals(rate, wave?.rate)
        assertEquals(0, trimSilence(ShortArray(500), rate).size)
    }

    @Test
    fun aPackOfABackupComesBackUnderItsIdOnce() {
        val zip = zipOf("action-left.wav" to WAVE, MANIFEST_NAME to MANIFEST)
        val made = (import(zip) as ImportResult.Imported).pack
        val archive = ByteArrayOutputStream().also { store().export(made, it) }.toByteArray()
        store().delete(made.id)
        assertTrue(store().restore(made.id, ByteArrayInputStream(archive)))
        assertTrue(store().restore(made.id, ByteArrayInputStream(archive)))
        assertEquals(listOf(made.id), store().list().map { it.id })
        assertFalse(store().restore("../out", ByteArrayInputStream(archive)))
    }
}
