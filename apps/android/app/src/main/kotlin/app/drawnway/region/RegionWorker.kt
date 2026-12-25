package app.drawnway.region

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.LocaleList
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.drawnway.MainActivity
import app.drawnway.PreferenceStore
import app.drawnway.R
import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFileKind
import app.drawnway.ui.regionDay
import app.drawnway.withLocales
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "RegionWorker"
private const val CHANNEL = "regions"
private const val UPDATED = "region-updated"

/**
 * Beside the notifications of the trip, whose numbers are 1 and up. One for all the regions: a
 * whole country is dozens of them waiting, and only the one that comes has something to tell.
 */
private const val NOTIFICATION = 4_201
private const val PERCENT = 100

internal const val REGION_ID = "id"
internal const val WITH_MAP = "map"
internal const val AUTOMATIC = "automatic"
internal const val DONE_BYTES = "done"
internal const val PROBLEM = "problem"

/** Regions come one after another: two at once would take twice the room and not half the time. */
private val oneAtATime = Mutex()

/** What the notification tells of the region that comes now. Those that wait show it too, for they have the same one. */
private val underWay = AtomicReference<Notification?>()

/** The files of a region that were asked for. The map is a choice, as it is a third of the size. */
internal fun RegionEntry.wanted(withMap: Boolean): RegionEntry =
    if (withMap) this else copy(files = files.filter { it.kind != RegionFileKind.MAP })

internal fun RegionEntry.downloadBytes(): Long = files.sumOf { it.bytes.toLong() }

/**
 * Brings one region. The system runs it when the network the driver chose is there, stops it when
 * that goes, and runs it again: it goes on from where it was.
 */
class RegionWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val texts = context.inAppLanguage()

    override suspend fun doWork(): Result {
        val files = RegionFiles.of(applicationContext)
        val wanted = wanted(files) ?: return failed(RegionProblem.Broken)
        // Before the wait: with no notification the system stops a work that waits for minutes.
        val begun = files.store.begun(wanted.entry)
        show(underWay.get() ?: notification(wanted.entry, begun))
        val problem =
            oneAtATime.withLock {
                try {
                    show(notification(wanted.entry, begun).also(underWay::set))
                    files.writer(wanted.entry.id).withLock { bring(files, wanted) }
                } finally {
                    underWay.set(null)
                }
            }
        return when (problem) {
            null -> done(files, wanted.entry)
            RegionProblem.Network -> Result.retry()
            else -> failed(problem)
        }
    }

    private suspend fun wanted(files: RegionFiles): WantedRegion? =
        withContext(Dispatchers.IO) { files.wanted(inputData.getString(REGION_ID), inputData.getBoolean(WITH_MAP, true)) }

    private suspend fun bring(
        files: RegionFiles,
        wanted: WantedRegion,
    ): RegionProblem? {
        val problem = fetch(files, wanted)
        return if (problem == RegionProblem.Broken) again(files, wanted) else problem
    }

    /** The list kept here can be older than the files: a newer one takes the place of the old. */
    private suspend fun again(
        files: RegionFiles,
        wanted: WantedRegion,
    ): RegionProblem? {
        val newer = if (files.renewList()) wanted(files) else null
        if (newer == null || newer.entry == wanted.entry) return RegionProblem.Broken
        files.store.dropBegunBefore(newer.entry)
        return fetch(files, newer)
    }

    private suspend fun fetch(
        files: RegionFiles,
        wanted: WantedRegion,
    ): RegionProblem? {
        val drawable = files.fetchBasics()
        if (!drawable && wanted.entry.files.any { it.kind == RegionFileKind.MAP }) return RegionProblem.Network
        setProgress(workDataOf(DONE_BYTES to files.store.begun(wanted.entry)))
        return files.fetch.fetch(wanted.entry, wanted.list) { done ->
            setProgress(workDataOf(DONE_BYTES to done))
            show(notification(wanted.entry, done).also(underWay::set))
        }
    }

    private suspend fun done(
        files: RegionFiles,
        asked: RegionEntry,
    ): Result {
        // One the driver asked for is watched on its page.
        if (inputData.getBoolean(AUTOMATIC, false)) {
            // A newer one than was asked for may have been brought.
            val kept = withContext(Dispatchers.IO) { files.store.ready() }.firstOrNull { it.id == asked.id }
            tellUpdated(asked.copy(made = kept?.made ?: asked.made))
        }
        return Result.success()
    }

    private fun tellUpdated(entry: RegionEntry) {
        val context = applicationContext
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        context.makeChannel()
        val notification =
            NotificationCompat
                .Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_set_offline)
                .setContentTitle(texts.getString(R.string.region_updated, entry.name))
                .setContentText(texts.getString(R.string.region_made, regionDay(entry.made, texts.resources.configuration.locales[0])))
                .setAutoCancel(true)
                .setContentIntent(context.appOpening())
                .build()
        try {
            manager.notify(UPDATED, entry.id.hashCode(), notification)
        } catch (e: SecurityException) {
            Log.i(TAG, "Notifications were refused meanwhile", e)
        }
    }

    private fun Context.appOpening() =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun Context.makeChannel() =
        NotificationManagerCompat
            .from(this)
            .createNotificationChannel(
                NotificationChannel(CHANNEL, texts.getString(R.string.regions_title), NotificationManager.IMPORTANCE_LOW),
            )

    private fun failed(problem: RegionProblem): Result = Result.failure(workDataOf(PROBLEM to problem.name))

    /** Without the notification the system gives the work ten minutes at a time, which is enough to go on. */
    private suspend fun show(notification: Notification) {
        try {
            setForeground(foreground(notification))
        } catch (e: IllegalStateException) {
            Log.i(TAG, "The download goes on without a notification", e)
        }
    }

    private fun foreground(notification: Notification): ForegroundInfo {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        return ForegroundInfo(NOTIFICATION, notification, type)
    }

    private fun notification(
        entry: RegionEntry,
        done: Long,
    ): Notification {
        val context = applicationContext
        context.makeChannel()
        val total = entry.downloadBytes().coerceAtLeast(1)
        return NotificationCompat
            .Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_set_offline)
            .setContentTitle(texts.getString(R.string.region_getting, entry.name))
            .setContentText(
                texts.getString(
                    R.string.region_progress,
                    Formatter.formatShortFileSize(context, done),
                    Formatter.formatShortFileSize(context, total),
                ),
            ).setProgress(PERCENT, (done * PERCENT / total).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(context.appOpening())
            .addAction(0, texts.getString(R.string.region_pause), WorkManager.getInstance(context).createCancelPendingIntent(id))
            .build()
    }
}

/** The texts in the language chosen in the app, for work the system starts with no screen. */
private fun Context.inAppLanguage(): Context =
    PreferenceStore(this).read().language?.let { withLocales(LocaleList.forLanguageTags(it.tag)) } ?: this
