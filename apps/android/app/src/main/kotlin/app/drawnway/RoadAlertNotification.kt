package app.drawnway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.LocaleList
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.ui.formatShown
import kotlinx.coroutines.flow.Flow

private const val ALERT_CHANNEL_ID = "road_alerts"
private const val ALERT_NOTIFICATION_ID = 2
internal const val ACTION_DISMISS_ALERT = "app.drawnway.DISMISS_ROAD_ALERT"

/**
 * The road alert that drops over other apps during a trip. It makes no sound, the voice already
 * speaks. One id, so there is never more than one. Used from the main thread.
 */
internal class RoadAlertNotifier(
    private val context: Context,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var last: RoadHeadsUp? = null
    private var dismissed = false

    /** Shows what [alerts] says until the caller stops it, and takes the notification with it. */
    suspend fun follow(alerts: Flow<Pair<String, RoadHeadsUp?>>) {
        try {
            alerts.collect { (localeTags, alert) -> apply(localeTags, alert) }
        } finally {
            manager.cancel(ALERT_NOTIFICATION_ID)
            last = null
            dismissed = false
        }
    }

    fun dismissed() {
        dismissed = true
    }

    private fun apply(
        localeTags: String,
        next: RoadHeadsUp?,
    ) {
        val step = headsUpStep(last, next, dismissed)
        last = next
        when (step) {
            HeadsUpStep.Show -> {
                dismissed = false
                next?.let { post(localeTags, it, again = false) }
            }

            HeadsUpStep.Update -> {
                next?.let { post(localeTags, it, again = true) }
            }

            HeadsUpStep.Cancel -> {
                manager.cancel(ALERT_NOTIFICATION_ID)
                dismissed = false
            }

            HeadsUpStep.Keep -> {}
        }
    }

    private fun post(
        localeTags: String,
        alert: RoadHeadsUp,
        again: Boolean,
    ) {
        if (!manager.areNotificationsEnabled()) return
        val localized = context.withLocales(LocaleList.forLanguageTags(localeTags))
        if (!again) createChannel(localized)
        manager.notify(ALERT_NOTIFICATION_ID, build(localized, alert, again))
    }

    /** High importance is what makes it drop down. No sound and no vibration keep it silent. */
    private fun createChannel(localized: Context) {
        val channel =
            NotificationChannel(ALERT_CHANNEL_ID, localized.getString(R.string.road_alert_channel), NotificationManager.IMPORTANCE_HIGH)
        channel.setSound(null, null)
        channel.enableVibration(false)
        manager.createNotificationChannel(channel)
    }

    private fun build(
        localized: Context,
        alert: RoadHeadsUp,
        again: Boolean,
    ): Notification {
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val distance = formatShown(alert.distance, localized.resources.configuration.locales[0])
        val size = context.resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width)
        // Not setSilent: that also keeps a notification from dropping down.
        return NotificationCompat
            .Builder(localized, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_warning)
            .setLargeIcon(ContextCompat.getDrawable(context, alert.kind.icon)?.toBitmap(size, size))
            .setContentTitle(localized.getString(alert.kind.line, distance))
            .setContentText(alert.toll?.let { tollDetail(localized, it) })
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            // It names no place, so it reads the same on a locked screen.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(again)
            .setShowWhen(false)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setDeleteIntent(context.tripCommand(ACTION_DISMISS_ALERT))
            .build()
    }
}
