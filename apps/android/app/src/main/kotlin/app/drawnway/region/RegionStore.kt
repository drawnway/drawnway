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

/** Where each file of a region is kept once it is unpacked. */
internal val RegionFileKind.fileName: String
    get() =
        when (this) {
            RegionFileKind.ROADS -> "roads.tar"
            RegionFileKind.MAP -> "map.mbtiles"
            RegionFileKind.PLACES -> "places.db"
        }

/** A region whose files are all here, checked and unpacked. */
internal data class ReadyRegion(
    val id: String,
    /** The day its data was made. */
    val made: String,
    val folder: File,
    val bytes: Long,
) {
    fun file(kind: RegionFileKind): File? = File(folder, kind.fileName).takeIf(File::isFile)
}

/**
 * The regions kept on the device, one folder each, and inside it one for the day of its data. An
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

    /** Written beside and moved over, so an app closed halfway leaves the old list whole. */
    fun keepList(bytes: ByteArray) {
        try {
            root.mkdirs()
            val next = File(root, "$LIST.tmp")
            next.writeBytes(bytes)
            if (!next.renameTo(File(root, LIST))) throw IOException("the list could not be moved into place")
        } catch (e: IOException) {
            Log.w(TAG, "The list of regions was not kept", e)
        }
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
                    ?.let { made -> ReadyRegion(region.name, made.name, made, bytesIn(made)) }
            }.sortedBy(ReadyRegion::id)

    fun folderOf(entry: RegionEntry): File = File(File(root, entry.id), entry.made)

    fun partOf(
        folder: File,
        file: RegionFile,
    ): File = File(folder, file.kind.fileName + PART)

    /** What of a region that is not whole yet was already downloaded. */
    fun begun(entry: RegionEntry): Long {
        val folder = folderOf(entry)
        return entry.files.sumOf { file ->
            if (File(folder, file.kind.fileName).isFile) file.bytes.toLong() else partOf(folder, file).length()
        }
    }

    /** Says that the files of [entry] are whole, and drops the older ones. */
    fun finish(entry: RegionEntry) {
        val folder = folderOf(entry)
        if (!File(folder, READY).createNewFile() && !File(folder, READY).isFile) throw IOException("the region could not be marked")
        folder.parentFile
            ?.listFiles { other -> other.isDirectory && other != folder }
            .orEmpty()
            .forEach(::drop)
    }

    fun delete(id: String) {
        root
            .listFiles { region -> region.isDirectory && region.name == id }
            .orEmpty()
            .forEach(::drop)
    }

    private fun drop(folder: File) {
        // First the mark, so that one closed halfway is not taken for a whole region.
        File(folder, READY).delete()
        if (!folder.deleteRecursively()) Log.w(TAG, "Some files of a region were not deleted")
    }

    private fun bytesIn(folder: File): Long = folder.listFiles().orEmpty().sumOf(File::length)
}
