package app.drawnway

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

private const val UNIQUE = "cloud-send"
private const val UNIQUE_NOW = "cloud-send-now"

internal fun waitingCloud(context: Context): File = File(context.noBackupFilesDir, UNIQUE)

internal class WorkSendQueue(
    private val work: WorkManager,
) : SendQueue {
    override val runs: Flow<Any> get() = work.runStates(CloudSendWorker::class.java.name)

    override fun send(now: Boolean) {
        val request =
            OneTimeWorkRequestBuilder<CloudSendWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        work.enqueueWaiting(request, UNIQUE, UNIQUE_NOW, now)
    }

    override fun cancel() {
        work.cancelUniqueWork(UNIQUE)
        work.cancelUniqueWork(UNIQUE_NOW)
    }
}

/** Sends the waiting copy to the driver's own server. It needs nothing of the app but that file. */
class CloudSendWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val vault = cloudVault(applicationContext)
            val sealing = folderCopyVault(applicationContext)
            val service = davService(Dispatchers.IO)
            val seal: (File) -> Unit = { if (!isSealed(it)) sealing.sealInPlace(it) }
            carryStaged(waitingCloud(applicationContext), id, runAttemptCount) { copy ->
                sendWaiting(vault, service, copy, seal, System::currentTimeMillis)
            }.result()
        }
}
