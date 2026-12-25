package app.drawnway

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.LocaleList
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.util.Date

internal const val ACTION_PLAN_DUE = "app.drawnway.action.PLAN_DUE"
private const val CHANNEL = "planned_drives"
private const val PLAN_SCHEME = "drawnway-plan"

/** The one alarm of a plan, told from the others by its address. */
private fun alarmOf(
    context: Context,
    id: String,
): PendingIntent =
    PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, PlanReceiver::class.java).setAction(ACTION_PLAN_DUE).setData("$PLAN_SCHEME:$id".toUri()),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

/**
 * Asks to be woken when the notice of a plan is due, also while the phone sleeps. It is not an
 * exact alarm, which needs a permission: the system may bring it some minutes late. A notice
 * whose time has passed comes at once, unless the time to leave has passed too.
 */
internal fun scheduleNotice(
    context: Context,
    plan: PlannedDrive,
    nowMillis: Long,
) {
    if (plan.leaveAtMillis <= nowMillis) return
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return
    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.noticeAtMillis, alarmOf(context, plan.id))
}

/** Takes back the notice of a plan, waiting or already on screen. */
internal fun cancelNotice(
    context: Context,
    id: String,
) {
    NotificationManagerCompat.from(context).cancel(id, 0)
    context.getSystemService(AlarmManager::class.java)?.cancel(alarmOf(context, id))
}

/** Tells the driver when to leave. Says nothing where notifications are not allowed. */
internal fun postNotice(
    context: Context,
    plan: PlannedDrive,
) {
    if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return
    }
    // The language chosen in the app, which older versions of the system do not apply by themselves.
    val language = PreferenceStore(context).read().language
    val words = language?.let { context.withLocales(LocaleList.forLanguageTags(it.tag)) } ?: context
    val manager = NotificationManagerCompat.from(context)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, words.getString(R.string.planned_drives), NotificationManager.IMPORTANCE_HIGH),
    )
    val leave = DateFormat.getTimeFormat(words).format(Date(plan.leaveAtMillis))
    val notification =
        NotificationCompat
            .Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_navigation)
            .setContentTitle(words.getString(R.string.planned_leave_at, leave))
            .setContentText(plan.title)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            // Told again after a restart or an update, one still on screen makes no sound.
            .setOnlyAlertOnce(true)
            .setContentIntent(openingOf(context, plan))
            .build()
    manager.notify(plan.id, 0, notification)
}

/** The saved route a planned drive opens. */
private const val EXTRA_ROUTE = "app.drawnway.extra.PLANNED_ROUTE"

internal fun plannedRouteOf(intent: Intent?): String? =
    // Opened again from the recent apps, the system sends the old intent once more.
    intent?.takeIf { it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }?.getStringExtra(EXTRA_ROUTE)

/** Opens the app on a saved route, ready to start. */
internal fun routeOpening(
    context: Context,
    id: String,
): Intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_ROUTE, id)

/** Opens the app on the place or the saved route of the plan. */
internal fun planOpening(
    context: Context,
    plan: PlannedDrive,
): Intent {
    val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    plan.point?.let { open.setAction(Intent.ACTION_VIEW).setData(geoAddress(it).toUri()) }
    plan.routeId?.let { open.putExtra(EXTRA_ROUTE, it) }
    return open
}

private fun openingOf(
    context: Context,
    plan: PlannedDrive,
): PendingIntent {
    val open = planOpening(context, plan)
    return PendingIntent.getActivity(context, plan.id.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}
