package app.drawnway.region

import android.util.Log
import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFile
import app.drawnway.core.RegionFileKind
import java.io.File
import java.io.IOException

private const val TAG = "RegionStore"
private const val LIST = "list.json"
private const val READY = "ready"
private const val PART = ".part"

/** Beside a file, which of those published it is. */
private const val HASH = ".sha256"

/** How long a day is, as the list writes it. */
private const val DAY_CHARS = 10
private const val HASH_CHARS = 8

/** The list a region was brought with. It says what the files cover, whatever a newer list says. */
private const val COVERS = "covers.json"

/** Where each file of a region is kept once it is unpacked. */
internal val RegionFileKind.fileName: String
    get() =
        when (this) {
            RegionFileKind.ROADS -> "roads.tar"
            RegionFileKind.MAP -> "map.mbtiles"
            RegionFileKind.PLACES -> "places.db"
        }

/**
 * The day of its data, and which roads and places: two published on the same day are never mixed.
 * The map is not part of it, as it is added to a region already here.
 */
internal fun versionOf(entry: RegionEntry): String {
    val data = entry.files.filter { it.kind != RegionFileKind.MAP }.sortedBy { it.kind }
    return (listOf(entry.made) + data.map { it.sha256.take(HASH_CHARS) }).joinToString("-")
}

/** A region whose files are all here, checked and unpacked. */
internal data class ReadyRegion(
    val id: String,
    /** The day its data was made. */
    val made: String,
    val folder: File,
    val bytes: Long,
    /** As the list had them, for when it has the region no more. */
    val country: String = "",
    val name: String = id,
) {
    /** Whether [entry] is published with other roads or places than these, on the same day too. */
    fun isOlderThan(entry: RegionEntry): Boolean = made < entry.made || (made == entry.made && folder.name != versionOf(entry))

    /** Null for one brought before it was kept. */
    fun covers(): ByteArray? = File(folder, COVERS).takeIf(File::isFile)?.readBytes()

    fun file(kind: RegionFileKind): File? = File(folder, kind.fileName).takeIf(File::isFile)
}

/**
 * The regions kept on the device, one folder each, and inside it one for each version of its data. An
 * update is brought into a folder of its own, so the old data serves until the new is whole.
 * Every call reads or writes files, so none is for the main thread.
 */
internal class RegionStore(
    private val root: File,
) {
    /** The published list as last downloaded. */
    fun list(): ByteArray? =
        try {
            File(root, LIST).takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "The list of regions cannot be read", e)
            null
        }

    /** Written beside and moved over, so an app closed halfway leaves the old list whole. False when it was not kept. */
    @Synchronized
    fun keepList(bytes: ByteArray): Boolean =
        try {
            root.mkdirs()
            val next = File(root, "$LIST.tmp")
            next.writeBytes(bytes)
            if (!next.renameTo(File(root, LIST))) throw IOException("the list could not be moved into place")
            true
        } catch (e: IOException) {
            Log.w(TAG, "The list of regions was not kept", e)
            false
        }

    fun ready(): List<ReadyRegion> =
        root
            .listFiles(File::isDirectory)
            .orEmpty()
            .mapNotNull { region ->
                region
                    .listFiles { made -> File(made, READY).isFile }
                    .orEmpty()
                    .maxByOrNull(File::getName)
                    ?.let { made -> readyIn(region.name, made) }
            }.sortedBy(ReadyRegion::id)

    private fun readyIn(
        id: String,
        made: File,
    ): ReadyRegion {
        val said =
            try {
                File(made, READY).readLines()
            } catch (e: IOException) {
                Log.w(TAG, "The name of a region cannot be read", e)
                emptyList()
            }
        return ReadyRegion(id, made.name.take(DAY_CHARS), made, bytesIn(made), said.getOrNull(0).orEmpty(), said.getOrNull(1) ?: id)
    }

    fun folderOf(entry: RegionEntry): File = File(File(root, entry.id), versionOf(entry))

    fun partOf(
        folder: File,
        file: RegionFile,
    ): File = File(folder, file.kind.fileName + PART)

    /** Whether the file is here, whole, and the one the list has now. */
    fun has(
        folder: File,
        file: RegionFile,
    ): Boolean {
        val hash = File(folder, file.kind.fileName + HASH)
        return try {
            File(folder, file.kind.fileName).isFile && hash.isFile && hash.readText() == file.sha256
        } catch (e: IOException) {
            // Deleted while it was looked at.
            Log.w(TAG, "A file of a region cannot be told", e)
            false
        }
    }

    fun keepHash(
        folder: File,
        file: RegionFile,
    ) = File(folder, file.kind.fileName + HASH).writeText(file.sha256)

    /** What of a region that is not whole yet was already downloaded. */
    fun begun(entry: RegionEntry): Long {
        val folder = folderOf(entry)
        return entry.files.sumOf { file ->
            if (has(folder, file)) file.bytes.toLong() else partOf(folder, file).length()
        }
    }

    /** Says that the files of [entry], read from [list], are whole, and drops the older ones. */
    fun finish(
        entry: RegionEntry,
        list: ByteArray?,
    ) {
        val folder = folderOf(entry)
        if (entry.files.any { !has(folder, it) }) throw IOException("a file of the region is not there")
        // Only now: until the last file is here, those of before serve with what they cover.
        list?.let { File(folder, COVERS).writeBytes(it) }
        File(folder, READY).writeText("${entry.country}\n${entry.name}")
        folder.parentFile
            ?.listFiles { other -> other.isDirectory && other != folder }
            .orEmpty()
            .forEach(::drop)
    }

    /** Drops what was begun of an older [entry] and never became whole. Nothing would go on from it. */
    fun dropBegunBefore(entry: RegionEntry) {
        val now = folderOf(entry).name
        File(root, entry.id)
            .listFiles { made ->
                made.isDirectory && made.name != now && made.name.take(DAY_CHARS) <= entry.made && !File(made, READY).isFile
            }.orEmpty()
            .forEach(::drop)
    }

    fun delete(id: String) {
        val region = root.listFiles { region -> region.isDirectory && region.name == id }.orEmpty().firstOrNull() ?: return
        region.listFiles(File::isDirectory).orEmpty().forEach(::drop)
        region.delete()
    }

    private fun drop(folder: File) {
        // First the mark, so that one closed halfway is not taken for a whole region.
        File(folder, READY).delete()
        if (!folder.deleteRecursively()) Log.w(TAG, "Some files of a region were not deleted")
    }

    private fun bytesIn(folder: File): Long = folder.listFiles().orEmpty().sumOf(File::length)
}
