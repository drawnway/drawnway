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
import app.drawnway.withLocales
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "RegionWorker"
private const val CHANNEL = "regions"

/** Beside the notifications of the trip, whose numbers are 1 and up. */
private const val NOTIFICATION = 4_201
private const val PERCENT = 100

internal const val REGION_ID = "id"
internal const val WITH_MAP = "map"
internal const val DONE_BYTES = "done"
internal const val PROBLEM = "problem"

/** Regions come one after another: two at once would take twice the room and not half the time. */
private val oneAtATime = Mutex()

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

    override suspend fun doWork(): Result =
        oneAtATime.withLock {
            val files = RegionFiles.of(applicationContext)
            val entry = files.entry(inputData.getString(REGION_ID)) ?: return@withLock failed(RegionProblem.Broken)
            val wanted = entry.wanted(inputData.getBoolean(WITH_MAP, true))
            show(wanted, files.store.begun(wanted))
            files.fetchBasics()
            val problem =
                files.fetch.fetch(wanted) { done ->
                    setProgress(workDataOf(DONE_BYTES to done))
                    show(wanted, done)
                }
            when (problem) {
                null -> Result.success()
                RegionProblem.Network -> Result.retry()
                else -> failed(problem)
            }
        }

    private fun failed(problem: RegionProblem): Result = Result.failure(workDataOf(PROBLEM to problem.name))

    /** Without the notification the system gives the work ten minutes at a time, which is enough to go on. */
    private suspend fun show(
        entry: RegionEntry,
        done: Long,
    ) {
        try {
            setForeground(foreground(entry, done))
        } catch (e: IllegalStateException) {
            Log.i(TAG, "The download goes on without a notification", e)
        }
    }

    private fun foreground(
        entry: RegionEntry,
        done: Long,
    ): ForegroundInfo {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        return ForegroundInfo(NOTIFICATION, notification(entry, done), type)
    }

    private fun notification(
        entry: RegionEntry,
        done: Long,
    ): Notification {
        val context = applicationContext
        context
            .getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(CHANNEL, texts.getString(R.string.regions_title), NotificationManager.IMPORTANCE_LOW),
            )
        val total = entry.downloadBytes().coerceAtLeast(1)
        val app = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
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
            .setContentIntent(app)
            .addAction(0, texts.getString(R.string.region_pause), WorkManager.getInstance(context).createCancelPendingIntent(id))
            .build()
    }
}

/** The texts in the language chosen in the app, for work the system starts with no screen. */
private fun Context.inAppLanguage(): Context =
    PreferenceStore(this).read().language?.let { withLocales(LocaleList.forLanguageTags(it.tag)) } ?: this
