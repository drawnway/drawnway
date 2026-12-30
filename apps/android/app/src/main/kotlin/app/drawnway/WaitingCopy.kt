package app.drawnway

import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

private const val TAG = "WaitingCopy"

/** A waiting copy is taken away at most this often. */
private const val EVERY_MINUTES = 15L
private const val TRIES = 5

/** The copy that waits to be taken away. */
internal const val STAGED = "staged"

/** What became of one try at taking the copy away. */
internal enum class Delivery { Done, Again, Stop }

/** What became of a run of a worker. */
internal enum class Carried { Done, Retry, Failed }

/** Hands the copy staged in [waiting] to [send]. It is kept for another try, unless a newer one came meanwhile. */
internal suspend fun carryStaged(
    waiting: File,
    run: UUID,
    attempt: Int,
    send: suspend (File) -> Delivery,
): Carried {
    val staged = File(waiting, STAGED)
    // One of its own for each run, so two never write the same file.
    val sending = File(waiting, "sending-$run")
    // A run stopped half way is run again under the same id, and finds its file.
    if (!(sending.exists() || staged.renameTo(sending))) return Carried.Done
    val delivery = send(sending)
    if (delivery == Delivery.Again && !staged.exists()) sending.renameTo(staged)
    sending.delete()
    if (delivery == Delivery.Stop) staged.delete()
    return when {
        delivery == Delivery.Stop -> Carried.Failed
        delivery == Delivery.Done && !staged.exists() -> Carried.Done
        attempt < TRIES -> Carried.Retry
        else -> Carried.Failed
    }
}

/**
 * Asks for the waiting copy to be taken away. A request already counting down is kept,
 * so changes that follow each other do not put it off and end up in one copy.
 */
internal fun WorkManager.enqueueWaiting(
    request: OneTimeWorkRequest.Builder,
    unique: String,
    uniqueNow: String,
    now: Boolean,
) {
    val built =
        request
            .setInitialDelay(if (now) 0L else EVERY_MINUTES, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.LINEAR, EVERY_MINUTES, TimeUnit.MINUTES)
            .build()
    if (now) {
        enqueueUniqueWork(uniqueNow, ExistingWorkPolicy.REPLACE, built)
    } else {
        enqueueUniqueWork(unique, policyBeside(statesOf(unique)), built)
    }
}

private fun WorkManager.statesOf(unique: String): List<WorkInfo.State> =
    try {
        getWorkInfosForUniqueWork(unique).get().map { it.state }
    } catch (e: ExecutionException) {
        Log.w(TAG, "What is under way is not known (${e.javaClass.simpleName})")
        emptyList()
    }

/** One under way may be past looking for a copy, so another run comes after it. One yet to begin finds what is there by then. */
internal fun policyBeside(states: Collection<WorkInfo.State>): ExistingWorkPolicy {
    val yetToBegin = states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
    val underWay = WorkInfo.State.RUNNING in states
    return if (underWay && !yetToBegin) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
}

/** Says each time a run of the workers tagged [tag] began, ended or is to be tried again. */
internal fun WorkManager.runStates(tag: String): Flow<Set<Pair<UUID, WorkInfo.State>>> =
    getWorkInfosByTagFlow(tag)
        .map { runs -> runs.map { it.id to it.state }.toSet() }
        .distinctUntilChanged()
