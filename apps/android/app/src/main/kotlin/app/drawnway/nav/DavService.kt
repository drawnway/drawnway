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
import java.util.concurrent.TimeUnit

private const val FILE_NAME = "drawnway-backup.zip"
private const val PART_NAME = "drawnway-backup.zip.part"
private const val STILL_S = 60L
private const val WHOLE_CALL_MIN = 30L
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404

/** What a file sent to a folder that is not there is answered with. */
private const val HTTP_CONFLICT = 409

/** A folder on the driver's own server, and who opens it. */
internal class DavFolder(
    val address: HttpUrl,
    val user: String,
    val password: String,
)

/** What the server answered when asked about the backup there. */
internal sealed interface DavLook {
    /** [mark] changes when the file does. Null when the server gives none. */
    data class There(
        val mark: String?,
    ) : DavLook

    data object Missing : DavLook

    data class Failed(
        val problem: CloudProblem,
    ) : DavLook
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
        stop: suspend () -> CloudProblem? = { null },
    ): CloudProblem? =
        stop() ?: send(folder.request(PART_NAME).put(backup.asRequestBody("application/zip".toMediaType()))) {
            // Only here: asked to delete, a server that answers so may still have the backup.
            if (it.code == HTTP_CONFLICT) CloudProblem.NoFolder else it.problem(missing = CloudProblem.NoFolder)
        } ?: stop() ?: send(
            folder
                .request(PART_NAME)
                .header("Destination", folder.child(FILE_NAME).toString())
                .header("Overwrite", "T")
                .method("MOVE", null),
        ) { it.problem(missing = CloudProblem.BadAnswer) }

    /**
     * As [put], only while there is no file or it is still the one marked [known]. Asked again after
     * the upload, which takes long. A server that gives no mark is written to.
     */
    suspend fun putOver(
        folder: DavFolder,
        backup: File,
        known: String?,
    ): CloudProblem? =
        put(folder, backup) {
            when (val there = look(folder)) {
                is DavLook.There -> CloudProblem.Changed.takeIf { there.mark != null && there.mark != known }
                DavLook.Missing -> null
                is DavLook.Failed -> there.problem
            }
        }

    suspend fun look(folder: DavFolder): DavLook {
        var mark: String? = null
        val problem =
            send(folder.request(FILE_NAME).head()) {
                mark = it.mark()
                it.problem(missing = CloudProblem.NoBackup)
            }
        return looked(problem, mark)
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
        return looked(problem, mark)
    }

    private fun looked(
        problem: CloudProblem?,
        mark: String?,
    ): DavLook =
        when (problem) {
            null -> DavLook.There(mark)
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
