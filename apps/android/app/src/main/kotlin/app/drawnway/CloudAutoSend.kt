package app.drawnway

import android.util.Log
import app.drawnway.nav.DavFolder
import app.drawnway.nav.DavLook
import app.drawnway.nav.DavService
import app.drawnway.nav.endPrint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

/** What a restore changed is known by then. Any longer, and a choice the driver makes after it would be taken for part of it. */
private const val RESTORED_MS = 1_000L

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
        // One given up after many tries, as a server at home is while the driver is away, goes when the app opens.
        scope.launch(io) { staging.withLock { if (vault.auto && File(waiting, STAGED).exists()) queue.send(now = false) } }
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

    /** As [drop], and the change is known as not sent: should the app die here, the next opening makes the copy again. */
    private suspend fun setAside(): Boolean =
        withContext(io) {
            staging.withLock {
                // A change waits a few seconds for its copy, and until then only what it adds up to tells of it.
                val changed = vault.auto && lastPrint != null && lastPrint != vault.print
                val waited = changed || !waiting.list().isNullOrEmpty()
                if (waited) vault.print = null
                queue.cancel()
                waiting.deleteRecursively()
                waited
            }
        }

    /** What is on the phone now adds up to this. */
    val print: String? get() = lastPrint

    /** Runs [work] with nothing waiting. What waited is made again unless the server ends up with it, as [done] tells. */
    suspend fun <T> aside(
        done: (T) -> Boolean,
        work: suspend () -> T,
    ): T = alone({ result, _ -> done(result) }, work)

    /** As [aside], where [done] is also told whether something waited. */
    private suspend fun <T> alone(
        done: (T, waited: Boolean) -> Boolean,
        work: suspend () -> T,
    ): T {
        val waited = setAside()
        var ended = false
        try {
            return work().also { ended = done(it, waited) }
        } finally {
            if (!ended) withContext(NonCancellable + io) { stage(now = false) }
        }
    }

    /** What added up to [print] is on the server. */
    suspend fun sent(print: String?) = withContext(io) { print?.let { vault.print = it } }

    /**
     * Runs [restore] and takes what it changed as already on the server, so it is not sent back.
     * A change that waited before it is not there: that one goes, with what the restore brought.
     */
    suspend fun restoring(restore: suspend () -> Note): Note = alone({ _, waited -> !waited }) { settled(restore) }

    private suspend fun settled(restore: suspend () -> Note): Note {
        val done = CompletableDeferred<Boolean>()
        restored =
            scope.launch {
                if (done.await()) {
                    delay(RESTORED_MS)
                    sent(lastPrint)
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
): Delivery = cloudSending.withLock { if (vault.auto) trySending(vault, service, copy, seal, nowMs) else Delivery.Stop }

// A key of the phone that went bad can fail with any exception.
@Suppress("TooGenericExceptionCaught")
private suspend fun trySending(
    vault: CloudVault,
    service: DavService,
    copy: File,
    seal: (File) -> Unit,
    nowMs: () -> Long,
): Delivery {
    val folder = vault.folder()
    val problem =
        try {
            seal(copy)
            if (folder == null) CloudProblem.Storage else sendOver(vault, service, folder, copy)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            unread(e)
        } catch (e: RuntimeException) {
            unread(e)
        }
    val there = folder?.takeIf { problem == null }?.let { service.lookAtEnd(it) }
    currentCoroutineContext().ensureActive()
    vault.whileAuto {
        this.problem = problem
        if (there != null) {
            learnSent(there)
            sent(nowMs())
        }
    }
    return when (problem) {
        null -> Delivery.Done
        CloudProblem.Unreachable, CloudProblem.Busy -> Delivery.Again
        else -> Delivery.Stop
    }
}

private fun unread(cause: Exception): CloudProblem {
    Log.w(TAG, "The copy to send could not be read (${cause.javaClass.simpleName})")
    return CloudProblem.Backup
}

/** Sends [copy] unless the file there is of another phone. */
private suspend fun sendOver(
    vault: CloudVault,
    service: DavService,
    folder: DavFolder,
    copy: File,
): CloudProblem? {
    // The last send may have ended with nobody told: the file is ours when it ends as what went.
    if (vault.going != null) {
        val there = service.lookAtEnd(folder)
        if (there is DavLook.Failed) return there.problem
        vault.whileAuto { learnSent(there) }
    }
    val end = copy.inputStream().use { it.endPrint() }
    return service.putOver(folder, copy, vault.mark) { vault.whileAuto { going = end } }
}
