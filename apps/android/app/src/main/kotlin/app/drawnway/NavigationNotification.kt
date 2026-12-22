package app.drawnway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.LocaleList
import androidx.core.app.NotificationCompat
import app.drawnway.ui.formatShown

private const val CHANNEL_ID = "navigation"
internal const val NOTIFICATION_ID = 1
internal const val ACTION_STOP = "app.drawnway.STOP_NAVIGATION"
internal const val ACTION_PAUSE = "app.drawnway.PAUSE_NAVIGATION"
internal const val ACTION_RESUME = "app.drawnway.RESUME_NAVIGATION"

/** What a button outside the app, on the notification or the small window, asks of the trip. */
internal fun Context.tripCommand(action: String): PendingIntent =
    PendingIntent.getService(this, 0, Intent(this, NavigationService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

/** Uses the language selected in the app, including when it differs from the phone's. */
internal class NavigationNotification(
    private val context: Context,
    private var notice: GuidanceNotice,
    private var localeTags: String,
) {
    private var localized = context.withLocales(LocaleList.forLanguageTags(localeTags))
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    private val stop = context.tripCommand(ACTION_STOP)
    private val pause = context.tripCommand(ACTION_PAUSE)
    private val resume = context.tripCommand(ACTION_RESUME)

    init {
        createChannel()
    }

    private fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, localized.getString(R.string.navigation_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun build(): Notification {
        val distance = notice.distance?.let { formatShown(it, localized.resources.configuration.locales[0]) }
        val paused = notice.title == R.string.paused
        val left =
            notice.left?.let {
                localized.getString(R.string.remaining, formatShown(it, localized.resources.configuration.locales[0]))
            }
        val detail = if (notice.title == R.string.navigation_active) localized.getString(R.string.remaining, distance) else distance
        val told = { visibility: Int ->
            NotificationCompat
                .Builder(localized, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_navigation)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setOngoing(true)
                .setVisibility(visibility)
                .setSubText(left)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentTitle(localized.getString(notice.title))
                .setContentText(detail)
                .setContentIntent(open)
                .apply { notice.progress?.let { setProgress(PROGRESS_STEPS, it, false) } }
        }
        // A locked screen that hides private notifications shows the turn and the distances,
        // which name no place, and not the buttons: whoever holds the phone without unlocking
        // it does not pause or end the trip.
        val onLockedScreen = told(NotificationCompat.VISIBILITY_PUBLIC).build()
        return told(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(onLockedScreen)
            .addAction(0, localized.getString(if (paused) R.string.resume_continue else R.string.pause), if (paused) resume else pause)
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
