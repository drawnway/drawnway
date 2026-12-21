package app.drawnway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.LocaleList
import androidx.core.app.NotificationCompat
import app.drawnway.ui.formatRounded

private const val CHANNEL_ID = "navigation"
internal const val NOTIFICATION_ID = 1
internal const val ACTION_STOP = "app.drawnway.STOP_NAVIGATION"

/** Uses the language selected in the app, including when it differs from the phone's. */
internal class NavigationNotification(
    private val context: Context,
    private var notice: GuidanceNotice,
    private var localeTags: String,
) {
    private var localized = context.withLocales(LocaleList.forLanguageTags(localeTags))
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
        createChannel()
    }

    private fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, localized.getString(R.string.navigation_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun build(): Notification {
        val distance = notice.meters?.let { formatRounded(it, localized.resources.configuration.locales[0]) }
        val detail = if (notice.title == R.string.navigation_active) localized.getString(R.string.remaining, distance) else distance
        return NotificationCompat
            .Builder(localized, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_navigation)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentTitle(localized.getString(notice.title))
            .setContentText(detail)
            .setContentIntent(open)
            .addAction(0, localized.getString(R.string.stop), stop)
            .build()
    }

    fun update(
        notice: GuidanceNotice = this.notice,
        localeTags: String = this.localeTags,
    ) {
        if (this.notice == notice && this.localeTags == localeTags) return
        this.notice = notice
        if (this.localeTags != localeTags) {
            this.localeTags = localeTags
            localized = context.withLocales(LocaleList.forLanguageTags(localeTags))
            createChannel()
        }
        if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, build())
    }
}
