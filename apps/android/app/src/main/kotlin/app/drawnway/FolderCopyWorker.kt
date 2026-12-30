package app.drawnway

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val TAG = "FolderCopyWorker"
private const val UNIQUE = "folder-copy"
private const val UNIQUE_NOW = "folder-copy-now"

internal fun waitingFolder(context: Context): File = File(context.noBackupFilesDir, UNIQUE)

/** Asks for the waiting copy to be taken to the folder. */
internal fun WorkManager.copyToFolder(now: Boolean) = enqueueWaiting(OneTimeWorkRequestBuilder<FolderCopyWorker>(), UNIQUE, UNIQUE_NOW, now)

internal fun WorkManager.cancelFolderCopy() {
    cancelUniqueWork(UNIQUE)
    cancelUniqueWork(UNIQUE_NOW)
}

/** Says each time a copy began, ended or is to be tried again. */
internal fun WorkManager.folderCopyStates(): Flow<Set<Pair<UUID, WorkInfo.State>>> = runStates(FolderCopyWorker::class.java.name)

/** Writes the waiting copy into the folder. It needs nothing of the app but that file. */
class FolderCopyWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val vault = folderCopyVault(applicationContext)
            val tree = vault.tree?.takeIf { vault.on }
            if (tree == null) return@withContext Result.success()
            val carried =
                carryStaged(waitingFolder(applicationContext), id, runAttemptCount) { copy ->
                    val problem = send(vault, tree.toUri(), copy)
                    vault.problem = problem
                    if (problem == null) Delivery.Done else Delivery.Again
                }
            carried.result()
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

internal fun Carried.result(): ListenableWorker.Result =
    when (this) {
        Carried.Done -> ListenableWorker.Result.success()
        Carried.Retry -> ListenableWorker.Result.retry()
        Carried.Failed -> ListenableWorker.Result.failure()
    }
