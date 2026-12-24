package app.drawnway.region

import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFile
import app.drawnway.nav.answered
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import kotlin.coroutines.coroutineContext

private const val BUFFER_BYTES = 64 * 1024

/** What one request asks for. Progress is told between two of them. */
private const val PIECE_BYTES = 8L * 1024 * 1024

/** Left free for the rest of the phone. */
private const val SPARE_BYTES = 200L * 1024 * 1024
private const val HTTP_PARTIAL = 206

/** The answers that say the file is not there, or not as long as the list says. Asked again they would be the same. */
private val NOT_THERE = setOf(404, 410, 416)
private const val PACKED = ".gz"
private const val UNPACKING = ".tmp"

/** Why a region did not arrive. */
enum class RegionProblem {
    /** The device has no room for it. Nothing was downloaded. */
    NoSpace,

    /** What arrived is not the file of the list, or the file is gone. What arrived is thrown away. */
    Broken,

    /** The connection was lost, or the server refused. What arrived is kept, to go on from there. */
    Network,
}

/** Thrown when a file is longer or other than the list says. */
private class NotTheFile(
    message: String,
) : IOException(message)

/**
 * Brings the files of a region. A download cut short goes on from the byte it stopped at, and a
 * file is used only when it is, byte for byte, the one that was published.
 */
internal class RegionFetch(
    private val client: Call.Factory,
    /** The address the paths of the list are under. */
    private val base: String,
    private val agent: String,
    private val store: RegionStore,
    private val io: CoroutineDispatcher,
    private val room: (File) -> Long = File::getUsableSpace,
) {
    /**
     * Null once every file is here. [onBytes] is told how much of the download is done. [list] is the
     * one [entry] was read from: another may be published while the files come.
     */
    suspend fun fetch(
        entry: RegionEntry,
        list: ByteArray? = null,
        onBytes: suspend (Long) -> Unit,
    ): RegionProblem? =
        withContext(io) {
            val folder = store.folderOf(entry)
            folder.mkdirs()
            val missing = entry.files.filterNot { store.has(folder, it) }
            // Left by an app closed while it unpacked. It would be counted as room taken.
            missing.forEach { File(folder, it.kind.fileName + UNPACKING).delete() }
            if (missing.sumOf { needed(folder, it) } + SPARE_BYTES > room(folder)) return@withContext RegionProblem.NoSpace
            try {
                for (file in missing) {
                    bring(folder, file) { onBytes(store.begun(entry)) }
                }
                store.finish(entry, list)
                null
            } catch (_: NotTheFile) {
                RegionProblem.Broken
            } catch (_: IOException) {
                coroutineContext.ensureActive()
                if (room(folder) < BUFFER_BYTES) RegionProblem.NoSpace else RegionProblem.Network
            }
        }

    /** The room a file still takes: what is not downloaded yet, and beside it what it unpacks to. */
    private fun needed(
        folder: File,
        file: RegionFile,
    ): Long {
        val left = file.bytes.toLong() - store.partOf(folder, file).length()
        return left + if (file.path.endsWith(PACKED)) file.unpacked.toLong() else 0
    }

    private suspend fun bring(
        folder: File,
        file: RegionFile,
        tell: suspend () -> Unit,
    ) {
        val part = store.partOf(folder, file)
        try {
            while (part.length() < file.bytes.toLong()) {
                val before = part.length()
                val upTo = minOf(before + PIECE_BYTES, file.bytes.toLong())
                request(file, before, upTo).answered(io) { save(it, part, before, file) }
                if (part.length() <= before) throw IOException("the server sent nothing")
                tell()
            }
            check(part, file)
            unpack(part, File(folder, file.kind.fileName), file)
            store.keepHash(folder, file)
        } catch (e: NotTheFile) {
            part.delete()
            throw e
        }
        part.delete()
        tell()
    }

    /** Asked for in pieces, so that progress is told between them and a pause loses one at most. */
    private fun request(
        file: RegionFile,
        from: Long,
        upTo: Long,
    ): Call =
        client.newCall(
            Request
                .Builder()
                .url(base + file.path)
                .header("User-Agent", agent)
                // As it is on the server: a packed answer would not match the bytes asked for.
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=$from-${upTo - 1}")
                .build(),
        )

    private fun save(
        response: Response,
        part: File,
        from: Long,
        file: RegionFile,
    ) {
        if (response.code in NOT_THERE) throw NotTheFile("the server has not the file of the list")
        val source =
            response.body?.byteStream()?.takeIf { response.isSuccessful } ?: throw IOException("the server answered ${response.code}")
        val goesOn = response.code == HTTP_PARTIAL
        // A server that sends the whole file whatever is asked starts it again.
        FileOutputStream(part, goesOn).use { out ->
            source.copyBounded(out, file.bytes.toLong() - if (goesOn) from else 0)
        }
    }

    private suspend fun check(
        part: File,
        file: RegionFile,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        part.inputStream().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != file.sha256) throw NotTheFile("the file is not the one published")
    }

    /** Unpacked beside and moved over, so a file with its own name is always whole. */
    private suspend fun unpack(
        part: File,
        target: File,
        file: RegionFile,
    ) {
        if (!file.path.endsWith(PACKED)) return part.moveTo(target)
        val running = coroutineContext
        val next = File(target.path + UNPACKING)
        try {
            GZIPInputStream(part.inputStream(), BUFFER_BYTES).use { input ->
                FileOutputStream(next).use { out ->
                    input.copyBounded(out, file.unpacked.toLong()) { running.ensureActive() }
                    out.fd.sync()
                }
            }
            next.moveTo(target)
        } catch (_: ZipException) {
            throw NotTheFile("the file cannot be unpacked")
        } catch (_: EOFException) {
            throw NotTheFile("the file ends too soon")
        } finally {
            next.delete()
        }
    }
}

private fun File.moveTo(target: File) {
    if (!renameTo(target)) throw IOException("the file could not be moved into place")
}

/** Copies all of it, or stops at [limit] bytes: a file must not fill the device. */
private fun InputStream.copyBounded(
    out: FileOutputStream,
    limit: Long,
    onStep: () -> Unit = {},
) {
    val buffer = ByteArray(BUFFER_BYTES)
    var left = limit
    while (true) {
        onStep()
        val read = read(buffer)
        if (read < 0) return
        left -= read
        if (left < 0) throw NotTheFile("the file is longer than the list says")
        out.write(buffer, 0, read)
    }
}
