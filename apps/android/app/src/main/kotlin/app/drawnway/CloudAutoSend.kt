package app.drawnway

import android.util.Log
import app.drawnway.nav.DavLook
import app.drawnway.nav.DavService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "CloudAutoSend"

/** Changes come in bursts, and the routes are read after the choices: wait for them to settle. */
private const val SETTLE_MS = 5_000L

/** Who takes the waiting copy to the server later. */
internal interface SendQueue {
    /** Says each time a send began, ended or is to be tried again. */
    val runs: Flow<Any>

    fun send(now: Boolean)

    fun cancel()
}

/**
 * Sends the backup after a change, when the driver asked for that. The copy is made on the phone at
 * once, and [CloudSendWorker] takes it to the server later.
 */
internal class CloudAutoSend(
    private val vault: CloudVault,
    private val queue: SendQueue,
    /** Where the copy waits for the worker. */
    private val waiting: File,
    private val write: suspend (File) -> Note,
    changes: Flow<Int>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    val runs: Flow<Any> get() = queue.runs
    private val staging = Mutex()
    private var restored: Job? = null

    @Volatile
    private var lastPrint: String? = null

    init {
        scope.launch {
            changes.distinctUntilChanged().collectLatest { print ->
                lastPrint = print.toString()
                delay(SETTLE_MS)
                restored?.join()
                withContext(io) { if (vault.print != print.toString()) stage(now = false) }
            }
        }
    }

    suspend fun turn(on: Boolean) {
        withContext(io) {
            vault.auto = on
            vault.problem = null
            if (on) stage(now = true) else drop()
        }
    }

    /** Forgets the copy that waits, and whoever was to take it. */
    suspend fun drop() =
        withContext(io) {
            staging.withLock {
                queue.cancel()
                waiting.deleteRecursively()
            }
        }

    /** Stages again what [drop] threw away, after a tap that did not end well. */
    suspend fun again() = withContext(io) { stage(now = false) }

    /** What is on the phone now was just sent by hand. */
    suspend fun sent() = withContext(io) { lastPrint?.let { vault.print = it } }

    /** Runs [restore] and takes what it changed as already on the server, so it is not sent back. */
    suspend fun restoring(restore: suspend () -> Note): Note {
        drop()
        val done = CompletableDeferred<Boolean>()
        restored =
            scope.launch {
                if (done.await()) {
                    delay(SETTLE_MS)
                    sent()
                }
            }
        return try {
            restore().also { done.complete(true) }
        } finally {
            done.complete(false)
        }
    }

    /** Makes the copy that waits for the worker, whole before it takes the place of an older one. */
    private suspend fun stage(now: Boolean) =
        staging.withLock {
            if (vault.auto && vault.server() != null) make(lastPrint, now)
        }

    // A damaged voice pack can fail with any exception.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun make(
        print: String?,
        now: Boolean,
    ) {
        val draft = File(waiting, "draft")
        try {
            put(draft)
            // Turned off or forgotten while it was made: the drop() that follows removes it.
            vault.whileAuto {
                if (print != null) this.print = print
                queue.send(now)
            }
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

    private suspend fun put(draft: File) {
        if (!waiting.isDirectory && !waiting.mkdirs()) throw IOException("no place for the copy")
        write(draft)
        if (!draft.renameTo(File(waiting, STAGED))) throw IOException("the copy was not put in place")
    }

    private fun notMade(cause: Exception) {
        Log.w(TAG, "A copy to send was not made (${cause.javaClass.simpleName})")
        vault.whileAuto { problem = CloudProblem.Backup }
    }
}

/** One try at sending [copy], which leaves in the vault what came of it. */
internal suspend fun sendWaiting(
    vault: CloudVault,
    service: DavService,
    copy: File,
    /** Encrypts the copy when the driver chose that after it was made. */
    seal: (File) -> Unit,
    nowMs: () -> Long,
): Delivery {
    if (!vault.auto) return Delivery.Stop
    val folder = vault.folder()
    val problem =
        try {
            seal(copy)
            if (folder == null) CloudProblem.Storage else service.putOver(folder, copy, vault.mark)
        } catch (e: IOException) {
            Log.w(TAG, "The copy to send could not be read (${e.javaClass.simpleName})")
            CloudProblem.Backup
        }
    val mark = folder?.takeIf { problem == null }?.let { service.look(it) as? DavLook.There }?.mark
    currentCoroutineContext().ensureActive()
    vault.whileAuto {
        this.problem = problem
        if (problem == null) {
            this.mark = mark
            sent(nowMs())
        }
    }
    return when (problem) {
        null -> Delivery.Done
        CloudProblem.Unreachable -> Delivery.Again
        else -> Delivery.Stop
    }
}
