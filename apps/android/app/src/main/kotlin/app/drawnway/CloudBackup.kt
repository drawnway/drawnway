package app.drawnway

import android.content.Context
import android.util.Log
import app.drawnway.nav.DavFolder
import app.drawnway.nav.DavService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Base64

private const val TAG = "CloudBackup"
private const val STORE = "cloud_backup"
private const val KEY_ALIAS = "drawnway.cloud_backup"
private const val KEY_SERVER = "server"
private const val KEY_USER = "user"
private const val KEY_PASSWORD = "password"
private const val KEY_SENT_AT = "sent_at"
private const val MAX_FIELD = 256

/** Why a backup did not go to the driver's own server, or did not come from it. */
enum class CloudProblem {
    BadAddress,
    Unreachable,
    Refused,
    NoFolder,
    NoBackup,
    BadAnswer,

    /** The phone could not keep the password encrypted. */
    Storage,

    /** The backup itself could not be written or read. */
    Backup,
}

/** What the screen shows of the driver's own server. */
data class CloudState(
    /** The address of the folder. Null when none is set up. */
    val server: String? = null,
    /** When the backup there was sent from this phone, in milliseconds since 1970. */
    val sentAt: Long? = null,
    val busy: Boolean = false,
    /** What the last backup or restore came to. */
    val note: Note? = null,
    val problem: CloudProblem? = null,
)

/** What the screen can ask of the driver's own server. */
class CloudActions(
    val state: StateFlow<CloudState>,
    /** Tries an address, a user and a password, and keeps them when they open the folder. */
    val connect: (String, String, String) -> Unit,
    val save: () -> Unit,
    val restore: () -> Unit,
    /** Deletes the backup from the server. What is on the phone stays. */
    val delete: () -> Unit,
    /** Wipes the address, the user and the password from the phone. The backup stays on the server. */
    val forget: () -> Unit,
)

/** The folder of the driver. Only the password is secret, and it is encrypted. */
internal class CloudVault(
    private val disk: TrackerDisk,
    private val box: SecretBox,
) {
    fun server(): String? = disk.read(KEY_SERVER)

    fun folder(): DavFolder? {
        val address = disk.read(KEY_SERVER)?.let(::trackerAddress)
        val sealed =
            try {
                disk.read(KEY_PASSWORD)?.let { Base64.getDecoder().decode(it) }
            } catch (_: IllegalArgumentException) {
                null
            }
        val password = sealed?.let(box::open)?.decodeToString()
        return if (address == null || password == null) null else DavFolder(address, disk.read(KEY_USER).orEmpty(), password)
    }

    /** Replaces the whole setup. False, with nothing kept, when the password cannot be encrypted. */
    fun save(folder: DavFolder): Boolean {
        disk.clear()
        val sealed = box.seal(folder.password.encodeToByteArray()) ?: return false
        disk.write(
            mapOf(
                KEY_SERVER to folder.address.toString(),
                KEY_USER to folder.user,
                KEY_PASSWORD to Base64.getEncoder().encodeToString(sealed),
            ),
        )
        return true
    }

    fun sentAt(): Long? = disk.read(KEY_SENT_AT)?.toLongOrNull()

    /** Keeps when a backup was sent, or that none is there any more. */
    fun sent(at: Long?) = disk.write(mapOf(KEY_SENT_AT to at?.toString().orEmpty()))

    fun forget() {
        disk.clear()
        box.destroy()
    }
}

/** Writes a backup to a file and brings one back from it. */
internal class BackupFiles(
    /** Where the file is meanwhile. */
    val scratch: File,
    val save: suspend (File) -> Note,
    val restore: suspend (File) -> Note,
)

/**
 * One backup on the driver's own WebDAV server, sent and brought back only at a tap. The calls
 * come from the main thread.
 */
internal class CloudBackup(
    private val vault: CloudVault,
    private val service: DavService,
    private val files: BackupFiles,
    private val scope: CoroutineScope,
    /** One lane for the vault, so that forgetting always comes after a save already under way. */
    private val lane: CoroutineDispatcher,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) {
    private val state = MutableStateFlow(CloudState(server = vault.server(), sentAt = vault.sentAt()))
    private var job: Job? = null

    val actions = CloudActions(state.asStateFlow(), ::connect, ::save, ::restore, ::delete, ::forget)

    private fun connect(
        address: String,
        user: String,
        password: String,
    ) {
        val server = trackerAddress(address)
        if (server == null || user.length > MAX_FIELD || password.length > MAX_FIELD) {
            state.value = state.value.copy(problem = CloudProblem.BadAddress)
            return
        }
        ask {
            val folder = DavFolder(server, user.trim(), password)
            val problem = service.check(folder) ?: if (withContext(lane) { vault.save(folder) }) null else CloudProblem.Storage
            CloudState(server = server.toString().takeIf { problem == null }, problem = problem)
        }
    }

    private fun save() =
        transfer { folder, file ->
            val note = files.save(file)
            service.put(folder, file)?.let { Outcome(problem = it) } ?: Outcome(note).also { keepSent(nowMs()) }
        }

    private fun delete() =
        ask {
            val folder = withContext(lane) { vault.folder() }
            val problem = if (folder == null) CloudProblem.Storage else service.delete(folder)
            // One that is not there is no longer kept as sent either.
            if (problem == null || problem == CloudProblem.NoBackup) keepSent(null)
            state.value.copy(note = Note.CloudCopyDeleted.takeIf { problem == null }, problem = problem)
        }

    private suspend fun keepSent(at: Long?) {
        withContext(lane) { vault.sent(at) }
        state.value = state.value.copy(sentAt = at)
    }

    private fun restore() =
        transfer { folder, file -> service.get(folder, file)?.let { Outcome(problem = it) } ?: Outcome(files.restore(file)) }

    private class Outcome(
        val note: Note? = null,
        val problem: CloudProblem? = null,
    )

    private fun transfer(work: suspend (DavFolder, File) -> Outcome) =
        ask {
            val folder = withContext(lane) { vault.folder() }
            val done = if (folder == null) Outcome(problem = CloudProblem.Storage) else withFile { work(folder, it) }
            state.value.copy(note = done.note, problem = done.problem)
        }

    // A damaged zip is reported by the reader as an IllegalArgumentException.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun withFile(work: suspend (File) -> Outcome): Outcome {
        val file = File(files.scratch, "cloud-backup.zip")
        return try {
            work(file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RestorePutAway) {
            Outcome()
        } catch (e: IOException) {
            failed(e)
        } catch (e: RuntimeException) {
            failed(e)
        } finally {
            if (file.exists() && !file.delete()) log("The copy of a backup was left in the cache")
        }
    }

    /** Only the class is logged: the message can hold a file name. */
    private fun failed(cause: Exception): Outcome {
        log("The backup failed (${cause.javaClass.simpleName})")
        return Outcome(problem = CloudProblem.Backup)
    }

    private fun forget() {
        job?.cancel()
        state.value = CloudState()
        scope.launch(lane) { vault.forget() }
    }

    /** One request at a time: a second tap while one is out does nothing. */
    private fun ask(request: suspend () -> CloudState) {
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, note = null, problem = null)
        job = scope.launch { state.value = request().copy(busy = false) }
    }
}

/** The cloud backup of the app, with what was set up before. */
internal fun cloudBackupFor(
    context: Context,
    backups: Backups,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
): CloudBackup {
    val sealing = folderCopyVault(context)
    return CloudBackup(
        vault = CloudVault(PreferencesDisk(context, STORE), KeystoreBox(KEY_ALIAS)),
        service = DavService(agent = "Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})", io = io),
        // Encrypted like the copies in a folder, when the driver chose that for those.
        files =
            BackupFiles(
                context.cacheDir,
                save = { file -> backups.saveTo(file).also { withContext(io) { sealing.sealInPlace(file) } } },
                restore = backups::restoreFrom,
            ),
        scope = scope,
        lane = io.limitedParallelism(1),
    )
}
