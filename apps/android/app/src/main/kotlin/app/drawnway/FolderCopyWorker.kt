package app.drawnway

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val TAG = "FolderCopyWorker"
private const val UNIQUE = "folder-copy"
private const val UNIQUE_NOW = "folder-copy-now"

/** A copy goes to the folder at most this often. */
private const val EVERY_MINUTES = 15L
private const val TRIES = 5

/** The copy that waits to go to the folder. */
internal const val STAGED = "staged"

internal fun waitingFolder(context: Context): File = File(context.noBackupFilesDir, UNIQUE)

/**
 * Asks for the waiting copy to be taken to the folder. A request already counting down is kept,
 * so changes that follow each other do not put it off and end up in one copy.
 */
internal fun WorkManager.copyToFolder(now: Boolean) {
    val request =
        OneTimeWorkRequestBuilder<FolderCopyWorker>()
            .setInitialDelay(if (now) 0L else EVERY_MINUTES, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.LINEAR, EVERY_MINUTES, TimeUnit.MINUTES)
            .build()
    if (now) {
        enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.REPLACE, request)
    } else {
        enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, request)
    }
}

internal fun WorkManager.cancelFolderCopy() {
    cancelUniqueWork(UNIQUE)
    cancelUniqueWork(UNIQUE_NOW)
}

/** Says each time a copy began, ended or is to be tried again. */
internal fun WorkManager.folderCopyStates(): Flow<Set<Pair<UUID, WorkInfo.State>>> =
    getWorkInfosByTagFlow(FolderCopyWorker::class.java.name)
        .map { copies -> copies.map { it.id to it.state }.toSet() }
        .distinctUntilChanged()

/** Writes the waiting copy into the folder. It needs nothing of the app but that file. */
class FolderCopyWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val vault = folderCopyVault(applicationContext)
            val tree = vault.tree?.takeIf { vault.on }
            val waiting = waitingFolder(applicationContext)
            val staged = File(waiting, STAGED)
            // One of its own for each run, so two never write the same file.
            val sending = File(waiting, "sending-$id")
            // A run stopped half way is run again under the same id, and finds its file.
            if (tree == null || !(sending.exists() || staged.renameTo(sending))) return@withContext Result.success()
            val problem = send(vault, tree.toUri(), sending)
            vault.problem = problem
            // Kept for another try, unless a newer one came meanwhile.
            if (problem != null && !staged.exists()) sending.renameTo(staged)
            sending.delete()
            when {
                problem == null && !staged.exists() -> Result.success()
                runAttemptCount < TRIES -> Result.retry()
                else -> Result.failure()
            }
        }

    // The provider belongs to another app, which can fail with any exception.
    @Suppress("TooGenericExceptionCaught")
    private fun send(
        vault: FolderCopyVault,
        tree: Uri,
        copy: File,
    ): FolderProblem? =
        try {
            val name = copyName(LocalDateTime.now(ZoneOffset.UTC), isSealed(copy))
            CopyFolder(applicationContext.contentResolver, tree).add(copy, name, vault.writing, vault.made.toHashSet()) {
                vault.writing = it
            }
            vault.made += name
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            refused(e)
        } catch (e: RuntimeException) {
            refused(e)
        }

    private fun refused(cause: Exception): FolderProblem {
        Log.w(TAG, "The folder did not take the copy (${cause.javaClass.simpleName})")
        return FolderProblem.Folder
    }
}
