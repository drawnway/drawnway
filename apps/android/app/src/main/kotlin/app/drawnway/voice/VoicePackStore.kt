package app.drawnway.voice

import app.drawnway.AppLanguage
import app.drawnway.nav.readWave
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val MEGABYTE = 1024 * 1024
private const val ZIP_BYTES = 30L * MEGABYTE
private const val ENTRY_COUNT = 500
private const val ENTRY_BYTES = 2 * MEGABYTE
private const val TOTAL_BYTES = 60L * MEGABYTE
private const val STAGING = ".new-"
private const val VORBIS_AT = 29

/** A name with no folder in it: what keeps an archive from writing outside its own place. */
private val CLIP_NAME = Regex("[a-z0-9-]{1,64}\\.(ogg|wav)")
private val PACK_ID = Regex("[a-z0-9-]{1,64}")
private val LANGUAGES = AppLanguage.entries.map { it.tag.substringBefore('-') }.toSet()

/** Why a pack was not taken. */
enum class PackProblem { TooLarge, NotAPack, BadEntry, NoManifest, BadManifest, UnsupportedLanguage, NoClips, Failed }

/** How large a pack may be. A file from a stranger is not trusted to say how large it is. */
internal data class PackLimits(
    val zipBytes: Long = ZIP_BYTES,
    val entries: Int = ENTRY_COUNT,
    val entryBytes: Int = ENTRY_BYTES,
    val totalBytes: Long = TOTAL_BYTES,
)

internal sealed interface ImportResult {
    data class Imported(
        val pack: VoicePack,
    ) : ImportResult

    data class Refused(
        val problem: PackProblem,
    ) : ImportResult
}

private class Refusal(
    val problem: PackProblem,
) : IOException()

/**
 * The voice packs of the app, one folder each under [folder]. It holds data only: nothing in a
 * pack is ever run or loaded. Every call reads or writes files, so none is for the main thread.
 *
 * [knownClips] gives the clips the core can ask for in a language. Others are left out.
 */
internal class VoicePackStore(
    private val folder: File,
    private val knownClips: (language: String) -> Set<String>,
    private val limits: PackLimits = PackLimits(),
) {
    fun list(): List<VoicePack> =
        folder
            .listFiles()
            .orEmpty()
            .filter { it.isDirectory && PACK_ID.matches(it.name) }
            .mapNotNull(::read)
            .sortedBy { it.manifest.name.lowercase(Locale.ROOT) }

    /** Drops what an import cut short left behind. */
    fun cleanUp() {
        folder
            .listFiles()
            .orEmpty()
            .filter { it.name.startsWith(STAGING) }
            .forEach { it.deleteRecursively() }
    }

    fun delete(id: String) {
        if (PACK_ID.matches(id)) File(folder, id).deleteRecursively()
    }

    /** A file of its own for an archive on its way in or out. [cleanUp] drops one left behind. */
    fun scratch(): File {
        folder.mkdirs()
        return File(folder, "$STAGING${UUID.randomUUID()}.zip")
    }

    /**
     * Copies an archive to [target] without taking it in, and no further than [import] needs to
     * see that it is too large. A copy that fails leaves no file.
     */
    fun fetch(
        source: InputStream,
        target: File,
    ) {
        var whole = false
        try {
            target.outputStream().use { copyAtMost(source, it, limits.zipBytes + 1) }
            whole = true
        } finally {
            if (!whole) target.delete()
        }
    }

    /** Takes in a pack of a backup under the id it had. Answers whether it is here now. */
    fun restore(
        id: String,
        source: InputStream,
    ): Boolean {
        if (!PACK_ID.matches(id)) return false
        val here = { File(folder, id).isDirectory }
        return here() || import(source, id) is ImportResult.Imported || here()
    }

    /** Takes a ZIP archive in. Nothing of it stays unless all of it passed. */
    fun import(
        source: InputStream,
        id: String = UUID.randomUUID().toString(),
    ): ImportResult =
        staged(id) { staging ->
            unpack(source, staging)
            val manifest = manifestIn(staging)
            val language = Locale.forLanguageTag(manifest.language).language
            if (language !in LANGUAGES) refuse(PackProblem.UnsupportedLanguage)
            keepKnown(staging, knownClips(manifest.language))
        }

    /** Makes a pack of clips recorded here. The files are copied. */
    fun create(
        manifest: PackManifest,
        clips: List<File>,
    ): ImportResult =
        staged(UUID.randomUUID().toString()) { staging ->
            File(staging, MANIFEST_NAME).writeText(manifest.toJson())
            manifestIn(staging)
            val named = clips.filter { CLIP_NAME.matches(it.name) }
            if (named.isEmpty()) refuse(PackProblem.NoClips)
            named.forEach { it.copyTo(File(staging, it.name)) }
        }

    /** Writes a pack as the ZIP archive that [import] reads. */
    fun export(
        pack: VoicePack,
        target: OutputStream,
    ) {
        ZipOutputStream(target).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_NAME))
            zip.write(pack.manifest.toJson().toByteArray())
            zip.closeEntry()
            for (file in pack.files.sortedBy { it.name }) {
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun staged(
        id: String,
        fill: (File) -> Unit,
    ): ImportResult {
        // Its own folder each time: two of the same pack at once must not clear each other's.
        val staging = File(folder, "$STAGING${UUID.randomUUID()}")
        val problem =
            try {
                if (!staging.mkdirs()) refuse(PackProblem.Failed)
                fill(staging)
                if (!staging.renameTo(File(folder, id))) refuse(PackProblem.Failed)
                null
            } catch (refusal: Refusal) {
                refusal.problem
            } catch (_: IOException) {
                PackProblem.Failed
            }
        staging.deleteRecursively()
        val pack = if (problem == null) read(File(folder, id)) else null
        return pack?.let(ImportResult::Imported) ?: ImportResult.Refused(problem ?: PackProblem.Failed)
    }

    private fun unpack(
        source: InputStream,
        into: File,
    ) {
        try {
            ZipInputStream(Capped(source, limits.zipBytes)).use { zip -> unpackAll(zip, into) }
        } catch (refusal: Refusal) {
            throw refusal
        } catch (_: IOException) {
            refuse(PackProblem.NotAPack)
        } catch (_: IllegalArgumentException) {
            // A name that is not valid text.
            refuse(PackProblem.NotAPack)
        }
    }

    private fun unpackAll(
        zip: ZipInputStream,
        into: File,
    ) {
        val names = HashSet<String>()
        var total = 0L
        var entry = zip.nextEntry
        while (entry != null) {
            val name = entry.name
            if (names.size >= limits.entries) refuse(PackProblem.TooLarge)
            val allowed = name == MANIFEST_NAME || CLIP_NAME.matches(name)
            // One clip in two formats would leave which one is heard to chance.
            if (entry.isDirectory || !allowed || !names.add(name.substringBeforeLast('.'))) refuse(PackProblem.BadEntry)
            total += copyCapped(zip, File(into, name))
            if (total > limits.totalBytes) refuse(PackProblem.TooLarge)
            entry = zip.nextEntry
        }
        if (names.isEmpty()) refuse(PackProblem.NotAPack)
    }

    /** The bytes written. The size the archive declares is not believed: they are counted. */
    private fun copyCapped(
        zip: InputStream,
        target: File,
    ): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var written = 0L
        target.outputStream().use { out ->
            var read = zip.read(buffer)
            while (read >= 0) {
                written += read
                if (written > limits.entryBytes) refuse(PackProblem.TooLarge)
                out.write(buffer, 0, read)
                read = zip.read(buffer)
            }
        }
        return written
    }

    private fun manifestIn(pack: File): PackManifest {
        val file = File(pack, MANIFEST_NAME)
        if (!file.isFile) refuse(PackProblem.NoManifest)
        val manifest = if (file.length() <= MANIFEST_BYTES) readManifest(file.readBytes()) else null
        return manifest ?: refuse(PackProblem.BadManifest)
    }

    /** Removes the clips the core never asks for and those that are not the audio they say. */
    private fun keepKnown(
        pack: File,
        known: Set<String>,
    ) {
        var kept = 0
        for (file in pack.listFiles().orEmpty()) {
            if (file.name == MANIFEST_NAME) continue
            if (file.nameWithoutExtension in known && isAudio(file)) kept++ else file.delete()
        }
        if (kept == 0) refuse(PackProblem.NoClips)
    }

    private fun read(pack: File): VoicePack? {
        val manifest =
            try {
                manifestIn(pack)
            } catch (_: IOException) {
                null
            }
        val clips =
            pack
                .listFiles()
                .orEmpty()
                .filter { CLIP_NAME.matches(it.name) }
                .associateBy { it.nameWithoutExtension }
        return manifest?.let { VoicePack(pack.name, it, clips) }
    }
}

private fun refuse(problem: PackProblem): Nothing = throw Refusal(problem)

private fun copyAtMost(
    source: InputStream,
    target: OutputStream,
    limit: Long,
) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var left = limit
    while (left > 0) {
        val read = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
        if (read < 0) break
        target.write(buffer, 0, read)
        left -= read
    }
}

/** What every Ogg file starts with. */
private const val OGG_MARK = "OggS"

/** The header of the format the name says. A broken body is left to the player to refuse. */
private fun isAudio(file: File): Boolean {
    if (file.extension == "wav") return readWave(file.readBytes()) != null
    val head = ByteArray(VORBIS_AT + "vorbis".length)
    val read = file.inputStream().use { it.read(head) }
    return read == head.size && head.decodeToString(0, OGG_MARK.length) == OGG_MARK && head.decodeToString(VORBIS_AT, head.size) == "vorbis"
}

/** Stops the reading of an archive larger than [limit]. */
private class Capped(
    source: InputStream,
    private val limit: Long,
) : FilterInputStream(source) {
    private var count = 0L

    override fun read(): Int = super.read().also { if (it >= 0) add(1) }

    override fun read(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int = super.read(bytes, offset, length).also { if (it > 0) add(it) }

    private fun add(read: Int) {
        count += read
        if (count > limit) refuse(PackProblem.TooLarge)
    }
}
