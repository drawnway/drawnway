package app.drawnway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.drawnway.ui.formatRounded

private const val CHANNEL_ID = "navigation"
internal const val NOTIFICATION_ID = 1
internal const val ACTION_STOP = "app.drawnway.STOP_NAVIGATION"

/** Uses the language selected in the app, including when it differs from the phone's. */
internal class NavigationNotification(
    private val context: Context,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    private val stop =
        PendingIntent.getService(
            context,
            0,
            Intent(context, NavigationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.navigation_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun build(notice: GuidanceNotice): Notification {
        val distance = notice.meters?.let { formatRounded(it, context.resources.configuration.locales[0]) }
        val detail = if (notice.title == R.string.navigation_active) context.getString(R.string.remaining, distance) else distance
        return NotificationCompat
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_navigation)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentTitle(context.getString(notice.title))
            .setContentText(detail)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.stop), stop)
            .build()
    }

    fun update(notice: GuidanceNotice) {
        if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, build(notice))
    }
}
