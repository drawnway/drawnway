package app.drawnway

import android.content.Context
import android.util.Log
import androidx.work.WorkManager
import app.drawnway.nav.DavFolder
import app.drawnway.nav.DavLook
import app.drawnway.nav.DavService
import app.drawnway.nav.endPrint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID

private const val TAG = "CloudBackup"
private const val STORE = "cloud_backup"
private const val KEY_ALIAS = "drawnway.cloud_backup"
private const val KEY_SERVER = "server"
private const val KEY_USER = "user"
private const val KEY_PASSWORD = "password"
private const val KEY_SENT_AT = "sent_at"
private const val KEY_AUTO = "auto"
private const val KEY_PRINT = "print"
private const val KEY_MARK = "mark"
private const val KEY_GOING = "going"
private const val KEY_PHONE = "phone"
private const val PHONE_LETTERS = 8
private const val KEY_PROBLEM = "problem"
private const val MAX_FIELD = 256

/** The app and the worker write the same store: a send that ends late must not write after a forget. */
private val keeping = Any()

/** One file goes to the server at a time, by hand or by itself. */
internal val cloudSending = Mutex()

/** Why a backup did not go to the driver's own server, or did not come from it. */
enum class CloudProblem {
    BadAddress,
    Unreachable,

    /** Locked, restarting or asked too often: another try may do. */
    Busy,
    Refused,
    NoFolder,
    NoBackup,
    BadAnswer,

    /** The phone could not keep the password encrypted. */
    Storage,

    /** The backup itself could not be written or read. */
    Backup,

    /** The file there is not the one this phone knows, so it was not written over. */
    Changed,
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
    /** Changes are sent by themselves. */
    val auto: Boolean = false,
    /** Why the last send by itself did not end well. */
    val autoProblem: CloudProblem? = null,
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
    /** Turns sending by itself after changes on or off. */
    val turnAuto: (Boolean) -> Unit,
    /** Reads again what the last send, made with the app closed perhaps, came to. */
    val refresh: () -> Unit,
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
        return if (address == null || password == null) null else DavFolder(address, disk.read(KEY_USER).orEmpty(), password, phone())
    }

    private fun phone(): String =
        disk.read(KEY_PHONE)
            ?: "-${UUID.randomUUID().toString().take(PHONE_LETTERS)}".also { disk.write(mapOf(KEY_PHONE to it)) }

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

    var auto: Boolean
        get() = disk.read(KEY_AUTO) == true.toString()
        set(value) = disk.write(mapOf(KEY_AUTO to value.toString()))

    /** What the routes and choices added up to when the last copy to send was made. */
    var print: String?
        get() = disk.read(KEY_PRINT)?.takeIf { it.isNotEmpty() }
        set(value) = disk.write(mapOf(KEY_PRINT to value.orEmpty()))

    /** What the server said of the file this phone last sent or restored. */
    var mark: String?
        get() = disk.read(KEY_MARK)?.takeIf { it.isNotEmpty() }
        set(value) = disk.write(mapOf(KEY_MARK to value.orEmpty()))

    /** How a file sent ends, of which the server has not yet told the [mark]. */
    var going: String?
        get() = disk.read(KEY_GOING)?.takeIf { it.isNotEmpty() }
        set(value) = disk.write(mapOf(KEY_GOING to value.orEmpty()))

    /** Of the sends made by themselves only. */
    var problem: CloudProblem?
        get() = disk.read(KEY_PROBLEM)?.let { kept -> CloudProblem.entries.firstOrNull { it.name == kept } }
        set(value) = disk.write(mapOf(KEY_PROBLEM to value?.name.orEmpty()))

    /** The file [there] is the one that is [going], unless another phone put its own in that place meanwhile. */
    fun learnSent(there: DavLook) {
        if (there is DavLook.There && going != null && there.end == going) learn(there)
    }

    /** The file [there] is the one this phone sent or restored. With no answer what was sent is kept, to know it by. */
    fun learn(there: DavLook) {
        if (there is DavLook.Failed) return
        mark = (there as? DavLook.There)?.mark
        going = null
    }

    /** Writes only while sending by itself is still on. */
    fun whileAuto(write: CloudVault.() -> Unit) =
        synchronized(keeping) {
            if (auto) write()
        }

    fun forget() =
        synchronized(keeping) {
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
 * One backup on the driver's own WebDAV server, sent and brought back at a tap, and sent by
 * [CloudAutoSend] when the driver asked for that. The calls come from the main thread.
 */
internal class CloudBackup(
    private val vault: CloudVault,
    private val service: DavService,
    private val files: BackupFiles,
    private val auto: CloudAutoSend,
    private val scope: CoroutineScope,
    /** One lane for the vault, so that forgetting always comes after a save already under way. */
    private val lane: CoroutineDispatcher,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) {
    private val state =
        MutableStateFlow(CloudState(server = vault.server(), sentAt = vault.sentAt(), auto = vault.auto, autoProblem = vault.problem))
    private var job: Job? = null

    val actions = CloudActions(state.asStateFlow(), ::connect, ::save, ::restore, ::delete, ::forget, ::turnAuto, ::refresh)

    init {
        // The worker leaves in the vault when it sent, or why it did not.
        scope.launch { auto.runs.collect { refresh() } }
    }

    private fun turnAuto(on: Boolean) {
        if (state.value.server == null) return
        state.update { it.copy(auto = on, autoProblem = null) }
        scope.launch {
            auto.turn(on)
            refresh()
        }
    }

    private fun refresh() {
        scope.launch {
            val kept = withContext(lane) { CloudState(sentAt = vault.sentAt(), auto = vault.auto, autoProblem = vault.problem) }
            state.update { it.copy(sentAt = kept.sentAt, auto = kept.auto, autoProblem = kept.autoProblem) }
        }
    }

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
            // One that waits is older than this one, and would be sent over it.
            auto.aside(done = { it.problem == null }) { cloudSending.withLock { sendNow(folder, file) } }
        }

    private suspend fun sendNow(
        folder: DavFolder,
        file: File,
    ): Outcome {
        val print = auto.print
        val note = files.save(file)
        val problem =
            service.put(folder, file) { null.also { withContext(lane) { vault.going = file.inputStream().use { it.endPrint() } } } }
        if (problem != null) return Outcome(problem = problem)
        auto.sent(print)
        val there = service.lookAtEnd(folder)
        know { learnSent(there) }
        keepSent(nowMs())
        return Outcome(note)
    }

    private fun delete() =
        ask {
            val folder = withContext(lane) { vault.folder() }
            val gone = { problem: CloudProblem? -> problem == null || problem == CloudProblem.NoBackup }
            val problem =
                if (folder == null) {
                    CloudProblem.Storage
                } else {
                    auto.aside(done = gone) { cloudSending.withLock { service.delete(folder) } }
                }
            // One that is not there is no longer kept as sent either.
            if (gone(problem)) {
                // Else the next change would put the backup back.
                auto.turn(false)
                know { learn(DavLook.Missing) }
                keepSent(null)
            }
            val on = withContext(lane) { vault.auto }
            state.value.copy(auto = on, note = Note.CloudCopyDeleted.takeIf { problem == null }, problem = problem)
        }

    /** Keeps what this phone did to the file there, so what was wrong with sending by itself is over. */
    private suspend fun know(learn: CloudVault.() -> Unit) {
        withContext(lane) {
            vault.learn()
            vault.problem = null
        }
        state.update { it.copy(autoProblem = null) }
    }

    private suspend fun keepSent(at: Long?) {
        withContext(lane) { vault.sent(at) }
        state.value = state.value.copy(sentAt = at)
    }

    private fun restore() =
        transfer { folder, file ->
            when (val got = service.get(folder, file)) {
                is DavLook.Failed -> {
                    Outcome(problem = got.problem)
                }

                DavLook.Missing -> {
                    Outcome(problem = CloudProblem.NoBackup)
                }

                is DavLook.There -> {
                    val note = auto.restoring { files.restore(file) }
                    know { learn(got) }
                    Outcome(note)
                }
            }
        }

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
        scope.launch(lane) {
            vault.forget()
            auto.drop()
        }
    }

    /** One request at a time: a second tap while one is out does nothing. */
    private fun ask(request: suspend () -> CloudState) {
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, note = null, problem = null)
        job = scope.launch { state.value = request().copy(busy = false) }
    }
}

internal fun cloudVault(context: Context): CloudVault = CloudVault(PreferencesDisk(context, STORE), KeystoreBox(KEY_ALIAS))

internal fun davService(io: CoroutineDispatcher): DavService =
    DavService(agent = "Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})", io = io)

/** The cloud backup of the app, with what was set up before, sent by itself after [changes]. */
internal fun cloudBackupFor(
    context: Context,
    backups: Backups,
    changes: Flow<Int>,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
): CloudBackup {
    val sealing = folderCopyVault(context)
    val vault = cloudVault(context)
    val lane = io.limitedParallelism(1)
    // Encrypted like the copies in a folder, when the driver chose that for those.
    val save: suspend (File) -> Note = { file -> backups.saveTo(file).also { withContext(io) { sealing.sealInPlace(file) } } }
    return CloudBackup(
        vault = vault,
        service = davService(io),
        files = BackupFiles(context.cacheDir, save = save, restore = backups::restoreFrom),
        auto = CloudAutoSend(vault, WorkSendQueue(WorkManager.getInstance(context)), waitingCloud(context), save, changes, scope, lane),
        scope = scope,
        lane = lane,
    )
}
