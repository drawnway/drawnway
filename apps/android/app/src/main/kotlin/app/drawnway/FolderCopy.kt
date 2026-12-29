package app.drawnway

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.work.WorkManager
import app.drawnway.voice.VoicePacksState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.ZoneOffset

private const val TAG = "FolderCopy"

/** Changes come in bursts, and the routes are read after the choices: wait for them to settle. */
private const val SETTLE_MS = 5_000L
private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/** What the menu shows of the folder. */
data class FolderCopyState(
    /** The name of the folder picked. Null before one is. */
    val folder: String? = null,
    val on: Boolean = false,
    val encrypted: Boolean = false,
    val problem: FolderProblem? = null,
    /** When the last copy reached the folder. Null before the first. */
    val lastAtMillis: Long? = null,
    /** Something did not fit in the last copy. */
    val partly: Boolean = false,
    /** A folder was just picked and the driver is being asked whether to encrypt. */
    val asking: Boolean = false,
    /** The recovery code of a new key, shown until the driver says it is written down. */
    val code: String? = null,
)

/** What the menu can ask of the folder. */
class FolderCopyActions(
    val state: StateFlow<FolderCopyState>,
    /** The folder the system picker answered. */
    val picked: (Uri) -> Unit,
    val encrypt: (Boolean) -> Unit,
    /** The driver wrote the code down. */
    val written: () -> Unit,
    /** Gives up on the folder just picked. */
    val cancel: () -> Unit,
    val turn: (Boolean) -> Unit,
    /** From now on the copies, here and on the server, are not encrypted. */
    val stopSealing: () -> Unit,
    /** Reads again what the last copy, made with the app closed perhaps, came to. */
    val refresh: () -> Unit,
)

/**
 * Keeps a copy of the backup in a folder of the driver's choice. After a change the copy is made
 * on the phone at once, and [FolderCopyWorker] takes it to the folder later.
 */
internal class FolderCopy(
    private val resolver: ContentResolver,
    private val vault: FolderCopyVault,
    private val work: WorkManager,
    /** Where the copy waits for the worker. */
    private val waiting: File,
    private val write: suspend (File) -> Note,
    changes: Flow<Int>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private class Picked(
        val tree: Uri,
        val name: String,
        val key: ByteArray? = null,
    )

    private val state = MutableStateFlow(FolderCopyState())
    private var picked: Picked? = null
    private val staging = Mutex()

    @Volatile
    private var lastPrint: String? = null

    val actions = FolderCopyActions(state.asStateFlow(), ::pick, ::encrypt, ::written, ::cancel, ::turn, ::stopSealing, ::refresh)

    init {
        refresh()
        // The worker leaves in the vault when it wrote, or why it did not.
        scope.launch { work.folderCopyStates().collect { refresh() } }
        scope.launch {
            changes.distinctUntilChanged().collectLatest { print ->
                lastPrint = print.toString()
                delay(SETTLE_MS)
                withContext(io) { if (vault.on && vault.print != print.toString()) stage(print.toString(), now = false) }
            }
        }
    }

    private fun refresh() {
        scope.launch {
            val kept = withContext(io) { vault.shown() }
            state.update { kept.copy(asking = it.asking, code = it.code) }
        }
    }

    // The provider belongs to another app, which can fail with any exception.
    @Suppress("TooGenericExceptionCaught")
    private fun pick(tree: Uri) {
        scope.launch {
            try {
                val name =
                    withContext(io) {
                        resolver.takePersistableUriPermission(tree, ACCESS)
                        CopyFolder(resolver, tree).name()
                    }
                picked = Picked(tree, name ?: tree.lastPathSegment.orEmpty())
                state.update { it.copy(asking = true, problem = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w(TAG, "The folder was refused (${e.javaClass.simpleName})")
                state.update { it.copy(problem = FolderProblem.Folder) }
            }
        }
    }

    private fun encrypt(wanted: Boolean) {
        val chosen = picked ?: return
        if (!wanted) {
            keep(chosen)
            return
        }
        val key = newBackupKey()
        picked = Picked(chosen.tree, chosen.name, key)
        state.update { it.copy(asking = false, code = recoveryCodeOf(key)) }
    }

    private fun written() {
        picked?.let(::keep)
    }

    private fun cancel() {
        picked?.let { if (it.tree.toString() != vault.tree) release(it.tree) }
        picked = null
        state.update { it.copy(asking = false, code = null) }
    }

    /** Nothing is set up until here: a code never confirmed encrypts nothing. */
    private fun keep(chosen: Picked) {
        picked = null
        state.update { it.copy(asking = false, code = null) }
        scope.launch {
            withContext(io) {
                val before = vault.tree
                if (!vault.keep(chosen.tree.toString(), chosen.name, chosen.key)) {
                    vault.problem = FolderProblem.Key
                    return@withContext
                }
                if (before != null && before != chosen.tree.toString()) release(before.toUri())
                // A copy made for the setup before may be open, and this one may ask for encryption.
                staging.withLock { File(waiting, STAGED).delete() }
                stage(lastPrint, now = true)
            }
            refresh()
        }
    }

    private fun turn(on: Boolean) {
        scope.launch {
            withContext(io) {
                vault.turn(on)
                if (on) stage(lastPrint, now = true) else work.cancelFolderCopy()
            }
            refresh()
        }
    }

    private fun stopSealing() {
        scope.launch {
            withContext(io) {
                vault.unseal()
                // The one that waits is encrypted, and the driver now wants an open one.
                staging.withLock { File(waiting, STAGED).delete() }
                if (vault.on) stage(lastPrint, now = true)
            }
            refresh()
        }
    }

    private fun release(tree: Uri) {
        try {
            resolver.releasePersistableUriPermission(tree, ACCESS)
        } catch (e: SecurityException) {
            Log.w(TAG, "The folder was already let go (${e.javaClass.simpleName})")
        }
    }

    /**
     * Makes the copy that waits for the worker, whole before it takes the place of an older one.
     * A provider or a damaged voice pack can fail with any exception.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun stage(
        print: String?,
        now: Boolean,
    ) = staging.withLock {
        val draft = File(waiting, "draft")
        try {
            if (!waiting.isDirectory && !waiting.mkdirs()) throw IOException("no place for the copy")
            vault.partly = write(draft) == Note.BackupSavedPartly
            vault.sealInPlace(draft)
            if (!draft.renameTo(File(waiting, STAGED))) throw IOException("the copy was not put in place")
            if (print != null) vault.print = print
            work.copyToFolder(now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            notMade(e)
        } catch (e: RuntimeException) {
            notMade(e)
        } finally {
            draft.delete()
        }
    }

    private fun notMade(cause: Exception) {
        Log.w(TAG, "A copy was not made (${cause.javaClass.simpleName})")
        vault.problem = FolderProblem.Copy
        state.update { it.copy(problem = FolderProblem.Copy) }
    }
}

/** Everything whose change calls for a new copy, as one number. */
internal fun copyPrint(state: UiState): Int =
    listOf(
        state.preferences.toValues(),
        state.saved,
        encodePlaces(state.places),
        state.marks.entries
            .map { "${it.key.key}=${it.value}" }
            .sorted(),
        state.refused.toString(),
        encodeTrips(state.trips),
        state.ownAlerts,
    ).toString().hashCode()

/** Whether both hold the very same of what goes in a copy, which most changes on a trip leave alone. */
private fun sameToCopy(
    before: UiState,
    after: UiState,
): Boolean =
    listOf<(UiState) -> Any?>({ it.preferences }, { it.saved }, { it.places }, { it.marks }, { it.refused }, { it.trips }, { it.ownAlerts })
        .all { it(before) === it(after) }

/** The same number over time, with what is kept outside the state of the app: the recorded voices and the drives planned. */
internal fun copyPrints(
    states: Flow<UiState>,
    voices: Flow<VoicePacksState>,
    plans: Flow<List<PlannedDrive>>,
): Flow<Int> =
    combine(
        states.distinctUntilChanged(::sameToCopy).map(::copyPrint),
        voices.map { now -> now.packs.map { it.id } }.distinctUntilChanged(),
        plans,
    ) { print, packs, planned ->
        listOf(print, packs, planned).hashCode()
    }

/** The folder copy of the app, made after [changes]. */
internal fun folderCopyFor(
    context: Context,
    backups: Backups,
    changes: Flow<Int>,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
): FolderCopy =
    FolderCopy(
        resolver = context.contentResolver,
        vault = folderCopyVault(context),
        work = WorkManager.getInstance(context),
        waiting = waitingFolder(context),
        write = backups::saveTo,
        changes = changes,
        scope = scope,
        io = io,
    )

private fun FolderCopyVault.shown() =
    FolderCopyState(
        folder = name,
        on = on,
        encrypted = sealing,
        problem = problem,
        lastAtMillis =
            made
                .lastOrNull()
                ?.let(::copyMadeAt)
                ?.toInstant(ZoneOffset.UTC)
                ?.toEpochMilli(),
        partly = partly,
    )
