package app.drawnway.region

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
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
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private const val TAG_ALL = "region"
private const val RETRY_S = 30L

/** How a region stands on this device. */
sealed interface RegionStatus {
    data object Absent : RegionStatus

    /** Asked for, and waiting for its turn or for the network the driver chose. */
    data object Waiting : RegionStatus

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
    /** The driver is in it. */
    val here: Boolean = false,
)

data class RegionsState(
    val rows: List<RegionRow> = emptyList(),
    val loading: Boolean = false,
    /** The list could not be brought, and none is kept. */
    val unreachable: Boolean = false,
)

/** What the system says of the work on one region. */
internal class RegionJob(
    val state: WorkInfo.State,
    val done: Long,
    val problem: RegionProblem?,
)

/** Puts together what is published, what is kept and what is on its way. The region around the driver is first. */
internal fun rowsOf(
    entries: List<RegionEntry>,
    ready: Map<String, ReadyRegion>,
    jobs: Map<String, RegionJob>,
    begun: (RegionEntry) -> Long,
    here: String?,
): List<RegionRow> =
    entries
        .map { entry ->
            val kept = ready[entry.id]
            val outdated = kept != null && kept.made < entry.made
            RegionRow(
                entry = entry,
                status = statusOf(entry, kept.takeUnless { outdated }, jobs[entry.id], begun),
                keptBytes = kept?.bytes ?: 0,
                outdated = outdated,
                withoutMap = kept != null && entry.files.any { it.kind == RegionFileKind.MAP } && kept.file(RegionFileKind.MAP) == null,
                here = entry.id == here,
            )
        }.sortedWith(
            compareByDescending(RegionRow::here).thenByDescending { it.keptBytes > 0 }.thenBy { it.entry.country }.thenBy { it.entry.name },
        )

private fun statusOf(
    entry: RegionEntry,
    kept: ReadyRegion?,
    job: RegionJob?,
    begun: (RegionEntry) -> Long,
): RegionStatus =
    when (job?.state) {
        WorkInfo.State.RUNNING -> {
            RegionStatus.Getting(maxOf(job.done, begun(entry)))
        }

        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
            RegionStatus.Waiting
        }

        else -> {
            val done = begun(entry)
            when {
                kept != null -> RegionStatus.Ready
                job?.problem != null -> RegionStatus.Failed(job.problem)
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
    private val _state = MutableStateFlow(RegionsState())
    val state: StateFlow<RegionsState> = _state.asStateFlow()

    /** Written from the one collector of the work, and read where the rows are made. */
    @Volatile
    private var jobs = emptyMap<String, RegionJob>()

    @Volatile
    private var around: Point? = null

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
        val network = if (onlyWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request =
            OneTimeWorkRequestBuilder<RegionWorker>()
                .setInputData(workDataOf(REGION_ID to id, WITH_MAP to withMap))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_S, TimeUnit.SECONDS)
                .addTag(TAG_ALL)
                .addTag(tagOf(id))
                .build()
        work.enqueueUniqueWork(tagOf(id), ExistingWorkPolicy.REPLACE, request)
    }

    /** Stops the download. What arrived stays, to go on from there. */
    fun pause(id: String) {
        work.cancelUniqueWork(tagOf(id))
    }

    fun delete(id: String) {
        work.cancelUniqueWork(tagOf(id))
        scope.launch {
            withContext(io) { files.store.delete(id) }
            show(reload = true)
        }
    }

    private suspend fun show(reload: Boolean) {
        val rows =
            withContext(io) {
                if (reload) files.ready.reload()
                val list = files.entries()
                rowsOf(list, files.store.ready().associateBy(ReadyRegion::id), jobs, files.store::begun, around?.let(files.ready::regionAt))
            }
        _state.update { it.copy(rows = rows) }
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
        info.progress.getLong(DONE_BYTES, 0),
        info.outputData.getString(PROBLEM)?.let { name -> RegionProblem.entries.find { it.name == name } },
    )
