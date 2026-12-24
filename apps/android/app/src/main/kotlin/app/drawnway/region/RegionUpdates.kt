package app.drawnway.region

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFileKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private const val WEEKLY = "region-updates"

/** On the downloads nobody asked for, which end with the choice. */
private const val TAG_AUTOMATIC = "automatic-update"
private const val EVERY_DAYS = 7L
private const val RETRY_S = 30L

/** A region kept here that was published again. */
internal data class RegionUpdate(
    val id: String,
    /** The one kept has its map, so the newer one brings it too. */
    val withMap: Boolean,
)

/** The regions of [ready] that [published] has newer. */
internal fun updatesFor(
    published: List<RegionEntry>,
    ready: List<ReadyRegion>,
): List<RegionUpdate> =
    ready
        .filter { kept -> published.any { it.id == kept.id && it.files.isNotEmpty() && kept.isOlderThan(it) } }
        .map { RegionUpdate(it.id, withMap = it.file(RegionFileKind.MAP) != null) }

/**
 * Has the system look for newer regions once a week, while the driver wants it and a region is
 * kept. A phone that held it back runs it when the app is next opened.
 */
internal class RegionUpdates(
    work: WorkManager,
    scope: CoroutineScope,
    /** The choice in the menu. */
    wanted: Flow<Boolean>,
) {
    private val kept = MutableStateFlow<Boolean?>(null)

    init {
        scope.launch {
            // Not before the regions were read: to stop it and start it again would begin another week.
            combine(wanted, kept.filterNotNull()) { on, any -> on && any }.distinctUntilChanged().collect { on ->
                if (on) work.lookWeekly() else work.stopUpdates()
            }
        }
    }

    /** Told whether any region is kept each time that is read. */
    fun keeps(any: Boolean) {
        kept.value = any
    }
}

private fun WorkManager.stopUpdates() {
    cancelUniqueWork(WEEKLY)
    cancelAllWorkByTag(TAG_AUTOMATIC)
}

private fun WorkManager.lookWeekly() {
    // Hundreds of megabytes nobody asked for at that moment: never on a paid network.
    val constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
    val request = PeriodicWorkRequestBuilder<RegionUpdateWorker>(EVERY_DAYS, TimeUnit.DAYS).setConstraints(constraints).build()
    enqueueUniquePeriodicWork(WEEKLY, ExistingPeriodicWorkPolicy.KEEP, request)
}

/** Asks for the download of a region. One [automatic] waits for Wi-Fi, and tells the driver when it is done. */
internal fun WorkManager.bring(
    id: String,
    onlyWifi: Boolean,
    withMap: Boolean,
    automatic: Boolean = false,
) {
    val network = if (onlyWifi || automatic) NetworkType.UNMETERED else NetworkType.CONNECTED
    val request =
        OneTimeWorkRequestBuilder<RegionWorker>()
            .setInputData(workDataOf(REGION_ID to id, WITH_MAP to withMap, AUTOMATIC to automatic))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_S, TimeUnit.SECONDS)
            .addTag(TAG_ALL)
            .addTag(tagOf(id))
            .addTag(if (withMap) TAG_MAP else TAG_NO_MAP)
            .apply { if (automatic) addTag(TAG_AUTOMATIC) }
            .build()
    // One the driver asked for goes on as they asked for it.
    enqueueUniqueWork(tagOf(id), if (automatic) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
}

/** Reads the published list, and asks for each region kept here that has a newer one. */
class RegionUpdateWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val files = RegionFiles.of(applicationContext)
        if (kept(files).isEmpty()) return Result.success()
        if (!files.renewList()) return Result.retry()
        val updates = withContext(Dispatchers.IO) { updatesFor(files.entries(), files.store.ready()) }
        val work = WorkManager.getInstance(applicationContext)
        for (update in updates) work.bring(update.id, onlyWifi = true, withMap = update.withMap, automatic = true)
        return Result.success()
    }

    private suspend fun kept(files: RegionFiles) = withContext(Dispatchers.IO) { files.store.ready() }
}
