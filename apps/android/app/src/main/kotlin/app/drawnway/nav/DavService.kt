package app.drawnway.nav

import app.drawnway.BACKUP_MAX_BYTES
import app.drawnway.CloudProblem
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Answers of a server that is locked, asked too often, restarting or behind one that is. */
private val PASSING = setOf(408, 423, 429, 500, 502, 503, 504)

private const val FILE_NAME = "drawnway-backup.zip"
private const val STILL_S = 60L
private const val WHOLE_CALL_MIN = 30L
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404

/** What a file sent to a folder that is not there is answered with. */
private const val HTTP_CONFLICT = 409

/** The file there is no longer the one the request was for. */
private const val HTTP_PRECONDITION_FAILED = 412

/** How much of the end of a backup tells it from another: the list of its files with their sums, or the seal of an encrypted one. */
private const val END_BYTES = 64 * 1024

/** A folder on the driver's own server, and who opens it. */
internal class DavFolder(
    val address: HttpUrl,
    val user: String,
    val password: String,
    /** Tells what this phone is sending from what another sends to the same folder. */
    val phone: String = "",
) {
    internal val part: String get() = "drawnway-backup$phone.zip.part"
}

/** What the server answered when asked about the backup there. */
internal sealed interface DavLook {
    /** [mark] changes when the file does. Null when the server gives none. */
    data class There(
        val mark: String?,
        /** What [endPrint] tells of the file marked so. Null when only its mark was asked for. */
        val end: String? = null,
        /** The mark as the server compares it. Null when it gives none that says the file is the same to the byte. */
        val exact: String? = null,
    ) : DavLook

    data object Missing : DavLook

    data class Failed(
        val problem: CloudProblem,
    ) : DavLook
}

/** Tells a backup from any other by how it ends. Null when it is larger than one may be. */
internal fun InputStream.endPrint(): String? {
    val held = ByteArray(2 * END_BYTES)
    var size = 0
    var all = 0L
    var read = 0
    while (read >= 0 && all <= BACKUP_MAX_BYTES) {
        size += read
        if (size == held.size) {
            held.copyInto(held, 0, size - END_BYTES, size)
            size = END_BYTES
        }
        read = read(held, size, held.size - size)
        all += read
    }
    val end = held.copyOfRange(maxOf(0, size - END_BYTES), size)
    return if (read >= 0) null else Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(end))
}

/** A redirect is not followed: the password goes to the server the driver typed and nowhere else. */
private fun davClient(): OkHttpClient =
    OkHttpClient
        .Builder()
        .readTimeout(STILL_S, TimeUnit.SECONDS)
        .writeTimeout(STILL_S, TimeUnit.SECONDS)
        .callTimeout(WHOLE_CALL_MIN, TimeUnit.MINUTES)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

/** Keeps one backup in a WebDAV folder, as Nextcloud and many other servers have. Each call answers with what went wrong, or null. */
internal class DavService(
    private val agent: String,
    private val io: CoroutineDispatcher,
    private val client: Call.Factory = davClient(),
) {
    /** Whether the folder is there and opens. */
    suspend fun check(folder: DavFolder): CloudProblem? =
        send(folder.request("").header("Depth", "0").method("PROPFIND", null)) { it.problem(missing = CloudProblem.NoFolder) }

    /** Sent under another name and then renamed, so a transfer cut short leaves the backup before it whole. */
    suspend fun put(
        folder: DavFolder,
        backup: File,
        /** Asked once it is whole there, before it takes the place of the backup. */
        stop: suspend () -> CloudProblem? = { null },
    ): CloudProblem? = upload(folder, backup) ?: stop() ?: place(folder, over = null)

    private suspend fun upload(
        folder: DavFolder,
        backup: File,
    ): CloudProblem? =
        send(folder.request(folder.part).put(backup.asRequestBody("application/zip".toMediaType()))) {
            // Only here: asked to delete, a server that answers so may still have the backup.
            if (it.code == HTTP_CONFLICT) CloudProblem.NoFolder else it.problem(missing = CloudProblem.NoFolder)
        }

    /** Puts the file sent in the place of [over], and of no other: the server checks it as it renames. Null takes any place. */
    private suspend fun place(
        folder: DavFolder,
        over: DavLook?,
    ): CloudProblem? {
        val target = folder.child(FILE_NAME)
        val request =
            folder
                .request(folder.part)
                .header("Destination", target.toString())
                .header("Overwrite", if (over == DavLook.Missing) "F" else "T")
                .method("MOVE", null)
        (over as? DavLook.There)?.exact?.let { request.header("If", "<$target> ([$it])") }
        return send(request) {
            if (it.code == HTTP_PRECONDITION_FAILED) CloudProblem.Changed else it.problem(missing = CloudProblem.BadAnswer)
        }
    }

    /**
     * As [put], only while there is no file or it is still the one marked [known]. Asked again after
     * the upload, which takes long, and checked by the server as it renames.
     * A file with no mark may be of another phone, so it is left alone.
     */
    suspend fun putOver(
        folder: DavFolder,
        backup: File,
        known: String?,
        /** The file is whole on the server, and is about to take the place of the one before. */
        placing: () -> Unit,
    ): CloudProblem? {
        var there = look(folder)
        val problem =
            there.problemOver(known) ?: upload(folder, backup) ?: run {
                there = look(folder)
                there.problemOver(known)
            }
        if (problem != null) return problem
        placing()
        return place(folder, there)
    }

    private fun DavLook.problemOver(known: String?): CloudProblem? =
        when (this) {
            is DavLook.There -> CloudProblem.Changed.takeIf { mark == null || mark != known }
            DavLook.Missing -> null
            is DavLook.Failed -> problem
        }

    suspend fun look(folder: DavFolder): DavLook = looked(folder.request(FILE_NAME).head()) { null }

    /** As [look], with how the file ends, told by the same answer as its mark: the two are of one file. */
    suspend fun lookAtEnd(folder: DavFolder): DavLook =
        // A server that knows no ranges sends the whole of it.
        looked(folder.request(FILE_NAME).header("Range", "bytes=-$END_BYTES").get()) { it.body?.byteStream()?.endPrint() }

    private suspend fun looked(
        request: Request.Builder,
        end: (Response) -> String?,
    ): DavLook {
        var there = DavLook.There(mark = null)
        val problem =
            send(request) { response ->
                response.problem(missing = CloudProblem.NoBackup) ?: null.also {
                    val exact = response.header("ETag")?.takeIf { it.startsWith('"') }
                    there = DavLook.There(response.mark(), end(response), exact)
                }
            }
        return told(problem, there)
    }

    suspend fun get(
        folder: DavFolder,
        target: File,
    ): DavLook {
        var mark: String? = null
        val problem =
            send(folder.request(FILE_NAME).get()) { response ->
                mark = response.mark()
                response.problem(missing = CloudProblem.NoBackup) ?: response.saveTo(target)
            }
        return told(problem, DavLook.There(mark))
    }

    private fun told(
        problem: CloudProblem?,
        there: DavLook.There,
    ): DavLook =
        when (problem) {
            null -> there
            CloudProblem.NoBackup -> DavLook.Missing
            else -> DavLook.Failed(problem)
        }

    // A server may call the same file weak right after it was written, and strong later.
    private fun Response.mark(): String? = header("ETag")?.removePrefix("W/") ?: header("Last-Modified")

    suspend fun delete(folder: DavFolder): CloudProblem? =
        send(folder.request(FILE_NAME).delete()) { it.problem(missing = CloudProblem.NoBackup) }

    private fun DavFolder.request(name: String): Request.Builder =
        Request
            .Builder()
            .url(child(name))
            .header("Authorization", Credentials.basic(user, password, Charsets.UTF_8))
            .header("User-Agent", agent)

    private suspend fun send(
        request: Request.Builder,
        read: (Response) -> CloudProblem?,
    ): CloudProblem? =
        try {
            client.newCall(request.build()).answered(io, read)
        } catch (_: IOException) {
            CloudProblem.Unreachable
        }

    private fun Response.problem(missing: CloudProblem): CloudProblem? =
        when {
            isSuccessful -> null
            code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN -> CloudProblem.Refused
            code == HTTP_NOT_FOUND -> missing
            code in PASSING -> CloudProblem.Busy
            else -> CloudProblem.BadAnswer
        }

    private fun Response.saveTo(target: File): CloudProblem? {
        val source = body?.byteStream() ?: return CloudProblem.BadAnswer
        target.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var copied = 0L
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                copied += read
                if (copied > BACKUP_MAX_BYTES) return CloudProblem.BadAnswer
                output.write(buffer, 0, read)
            }
        }
        return null
    }
}

/** A file of the folder, or the folder itself with an empty [name]. */
private fun DavFolder.child(name: String): HttpUrl = address.newBuilder().addPathSegment(name).build()
