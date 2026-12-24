package app.drawnway.region

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFileKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG_ALL = "region"
private const val TAG_MAP = "with-map"
private const val TAG_NO_MAP = "without-map"
private const val RETRY_S = 30L

/** How a region stands on this device. */
sealed interface RegionStatus {
    data object Absent : RegionStatus

    /** Asked for, and waiting for its turn or for the network the driver chose. */
    data class Waiting(
        val forWifi: Boolean = false,
    ) : RegionStatus

    data class Getting(
        val done: Long,
    ) : RegionStatus

    /** Stopped on the way. What arrived is kept. */
    data class Paused(
        val done: Long,
    ) : RegionStatus

    data class Failed(
        val problem: RegionProblem,
    ) : RegionStatus

    data object Ready : RegionStatus
}

/** One region in the list. */
data class RegionRow(
    val entry: RegionEntry,
    val status: RegionStatus,
    /** What it takes on the device now. Zero when it is not there. */
    val keptBytes: Long = 0,
    /** A newer one was published. The one kept serves until the new one is whole. */
    val outdated: Boolean = false,
    /** It was brought without its map, which can still be added. */
    val withoutMap: Boolean = false,
    /** Whether the download under way brings the map. Null with none. */
    val bringsMap: Boolean? = null,
    /** The driver is in it. */
    val here: Boolean = false,
    /** The day of the data that serves: of the one kept, or of the one published when none is. */
    val made: String = entry.made,
)

data class RegionsState(
    val rows: List<RegionRow> = emptyList(),
    val loading: Boolean = false,
    /** The list could not be brought, and none is kept. */
    val unreachable: Boolean = false,
    /** The map on screen is drawn from the device, with nothing asked of the network. */
    val drawsMap: Boolean = false,
)

/** What the system says of the work on one region. */
internal class RegionJob(
    val state: WorkInfo.State,
    /** How much arrived. Null while it waits for the region before it. */
    val done: Long?,
    val problem: RegionProblem?,
    /** Asked for with Wi-Fi only. The choice in the menu may have changed since. */
    val onlyWifi: Boolean = false,
    val withMap: Boolean = true,
)

/** Puts together what is published, what is kept and what is on its way. The region around the driver is first. */
internal fun rowsOf(
    entries: List<RegionEntry>,
    ready: Map<String, ReadyRegion>,
    jobs: Map<String, RegionJob>,
    begun: (RegionEntry) -> Long,
    here: String?,
): List<RegionRow> =
    (entries + ready.values.filter { kept -> entries.none { it.id == kept.id } }.map(ReadyRegion::unlisted))
        .map { entry ->
            val kept = ready[entry.id]
            val outdated = kept != null && entry.files.isNotEmpty() && kept.isOlderThan(entry)
            RegionRow(
                entry = entry,
                status = statusOf(entry, kept.takeUnless { outdated }, jobs[entry.id], begun),
                keptBytes = kept?.bytes ?: 0,
                outdated = outdated,
                withoutMap = kept != null && entry.files.any { it.kind == RegionFileKind.MAP } && kept.file(RegionFileKind.MAP) == null,
                bringsMap = jobs[entry.id]?.takeIf { !it.state.isFinished }?.withMap,
                here = entry.id == here,
                made = kept?.made ?: entry.made,
            )
        }.sortedWith(
            compareByDescending(RegionRow::here).thenByDescending { it.keptBytes > 0 }.thenBy { it.entry.country }.thenBy { it.entry.name },
        )

/** A region kept here that is published no more. It stays in the menu, or it could not be deleted. */
private fun ReadyRegion.unlisted() = RegionEntry(id, country, name, made, files = emptyList())

private fun statusOf(
    entry: RegionEntry,
    kept: ReadyRegion?,
    job: RegionJob?,
    begun: (RegionEntry) -> Long,
): RegionStatus =
    when (job?.state) {
        WorkInfo.State.RUNNING -> {
            if (job.done == null) RegionStatus.Waiting() else RegionStatus.Getting(maxOf(job.done, begun(entry)))
        }

        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
            RegionStatus.Waiting(job.onlyWifi)
        }

        else -> {
            val done = begun(entry)
            when {
                // Also over a region that serves, when its map or a newer one did not arrive.
                job?.problem != null -> RegionStatus.Failed(job.problem)

                kept != null -> RegionStatus.Ready

                done > 0 -> RegionStatus.Paused(done)

                else -> RegionStatus.Absent
            }
        }
    }

/** The regions of the menu: which there are, how each stands, and what the driver can do with them. */
internal class Regions(
    context: Context,
    private val files: RegionFiles,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Where the driver is, which may take seconds to know. */
    private val here: suspend () -> Point?,
) {
    private val work = WorkManager.getInstance(context)
    private val showing = Mutex()
    private val _state = MutableStateFlow(RegionsState())
    val state: StateFlow<RegionsState> = _state.asStateFlow()

    /** Written from the one collector of the work, and read where the rows are made. */
    @Volatile
    private var jobs = emptyMap<String, RegionJob>()

    @Volatile
    private var around: Point? = null

    /** Deleted since they were last asked for: how their last download ended is of no use. */
    private val deleted: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        scope.launch(io) { files.ready.reload() }
        scope.launch {
            work.getWorkInfosByTagFlow(TAG_ALL).collect { infos ->
                val before = jobs
                jobs = infos.groupBy(::idOf).mapValues { (_, all) -> all.map(::jobOf).minBy { it.state.isFinished } }
                val ended = jobs.any { (id, job) -> job.state.isFinished && before[id]?.state != job.state }
                show(reload = ended)
            }
        }
    }

    /** The part of the map on screen. */
    @Volatile
    private var watched: MapArea? = null

    /** Told where the map on screen is each time it comes to rest. */
    fun watch(area: MapArea) {
        watched = area
        _state.update { it.copy(drawsMap = files.ready.mapHolds(area)) }
    }

    /** Brings the list again. Called when the driver opens the page. */
    fun refresh() {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true) }
        scope.launch {
            val arrived = files.renewList()
            show(reload = arrived)
            _state.update { it.copy(loading = false, unreachable = !arrived && it.rows.isEmpty()) }
            around = here() ?: return@launch
            show(reload = false)
        }
    }

    fun download(
        id: String,
        onlyWifi: Boolean,
        withMap: Boolean,
    ) {
        deleted -= id
        val network = if (onlyWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request =
            OneTimeWorkRequestBuilder<RegionWorker>()
                .setInputData(workDataOf(REGION_ID to id, WITH_MAP to withMap))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_S, TimeUnit.SECONDS)
                .addTag(TAG_ALL)
                .addTag(tagOf(id))
                .addTag(if (withMap) TAG_MAP else TAG_NO_MAP)
                .build()
        work.enqueueUniqueWork(tagOf(id), ExistingWorkPolicy.REPLACE, request)
    }

    /** Stops the download. What arrived stays, to go on from there. */
    fun pause(id: String) {
        work.cancelUniqueWork(tagOf(id))
    }

    fun delete(id: String) {
        deleted += id
        val cancelled = work.cancelUniqueWork(tagOf(id))
        scope.launch {
            cancelled.await()
            // The work lets go of the files a moment after it is cancelled.
            // Asked for again meanwhile, it stays.
            files.writer(id).withLock { if (id in deleted) withContext(io) { files.store.delete(id) } }
            // It forgets the end of every download, so not while another region has one to tell.
            if (jobs.none { (other, job) -> other != id && job.problem != null }) work.pruneWork().await()
            show(reload = true)
        }
    }

    /** One at a time, or what was read first could be shown last. */
    private suspend fun show(reload: Boolean) = showing.withLock { publish(reload) }

    private suspend fun publish(reload: Boolean) {
        val rows =
            withContext(io) {
                if (reload) files.ready.reload()
                val list = files.entries()
                val told = jobs.filterNot { (id, job) -> id in deleted && job.state.isFinished }
                rowsOf(list, files.store.ready().associateBy(ReadyRegion::id), told, files.store::begun, around?.let(files.ready::regionAt))
            }
        _state.update { it.copy(rows = rows, drawsMap = watched?.let(files.ready::mapHolds) == true) }
    }
}

private fun tagOf(id: String) = "$TAG_ALL:$id"

private fun idOf(info: WorkInfo): String =
    info.tags
        .firstOrNull { it.startsWith("$TAG_ALL:") }
        ?.substringAfter(':')
        .orEmpty()

private fun jobOf(info: WorkInfo) =
    RegionJob(
        info.state,
        info.progress.getLong(DONE_BYTES, -1).takeIf { it >= 0 },
        info.outputData.getString(PROBLEM)?.let { name -> RegionProblem.entries.find { it.name == name } },
        info.constraints.requiredNetworkType == NetworkType.UNMETERED,
        TAG_NO_MAP !in info.tags,
    )
