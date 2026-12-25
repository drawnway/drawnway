package app.drawnway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.LocaleList
import android.text.format.DateFormat
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import app.drawnway.car.DrawnwayCarAppService
import app.drawnway.core.ShownDistance
import app.drawnway.ui.Navy
import app.drawnway.ui.formatClock
import app.drawnway.ui.formatShown
import app.drawnway.ui.routeColorOnNavy
import java.time.ZoneId

private const val CHANNEL_ID = "navigation"
internal const val NOTIFICATION_ID = 1
internal const val ACTION_STOP = "app.drawnway.STOP_NAVIGATION"
internal const val ACTION_PAUSE = "app.drawnway.PAUSE_NAVIGATION"
internal const val ACTION_RESUME = "app.drawnway.RESUME_NAVIGATION"
internal const val ACTION_MUTE = "app.drawnway.MUTE_NAVIGATION"
internal const val ACTION_UNMUTE = "app.drawnway.UNMUTE_NAVIGATION"

/** The space around the sign in its circle, as a share of the circle. */
private const val BADGE_MARGIN_SHARE = 6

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
    private val openOnCar =
        CarPendingIntent.getCarApp(context, 0, Intent().setComponent(ComponentName(context, DrawnwayCarAppService::class.java)), 0)
    private val stop = context.tripCommand(ACTION_STOP)
    private val pause = context.tripCommand(ACTION_PAUSE)
    private val resume = context.tripCommand(ACTION_RESUME)
    private val mute = context.tripCommand(ACTION_MUTE)
    private val unmute = context.tripCommand(ACTION_UNMUTE)

    /** The badge drawn last, and the sign and color it is of: it is the same for most of the updates. */
    private var badge: Pair<Pair<Int, Int>, Bitmap?>? = null

    init {
        createChannel()
    }

    private fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, localized.getString(R.string.navigation_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun build(): Notification {
        // With the trip allowed over the lock screen, its buttons are there too. Otherwise a
        // locked screen that hides private notifications shows the turn and the distances,
        // which name no place, and not the buttons: whoever holds the phone without unlocking
        // it does not pause or end the trip.
        if (notice.overLock) return withActions(NotificationCompat.VISIBILITY_PUBLIC).build()
        val onLockedScreen = shown(NotificationCompat.VISIBILITY_PUBLIC).build()
        return withActions(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(onLockedScreen).build()
    }

    private fun withActions(visibility: Int): NotificationCompat.Builder =
        shown(visibility)
            .addAction(
                0,
                localized.getString(if (notice.paused) R.string.resume_continue else R.string.pause),
                if (notice.paused) resume else pause,
            ).addAction(
                0,
                localized.getString(if (notice.muted) R.string.notice_unmute else R.string.notice_mute),
                if (notice.muted) unmute else mute,
            ).addAction(0, localized.getString(R.string.stop), stop)

    private fun shown(visibility: Int): NotificationCompat.Builder {
        val distance = notice.distance?.let(::written)
        val trip = tripLine()
        val alert = roadLine()
        val builder =
            NotificationCompat
                .Builder(localized, CHANNEL_ID)
                .setSmallIcon(notice.icon)
                .setLargeIcon(badge(notice.icon))
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setOngoing(true)
                .setVisibility(visibility)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(Navy.toArgb())
                .setContentTitle(headline(distance))
                .setContentText(notice.note?.let { localized.getString(it) } ?: alert ?: trip)
                // A warning of the road takes the second line, and the arrival moves to the header.
                .setSubText(trip.takeIf { alert != null })
                .setContentIntent(open)
                // On a car screen a tap opens the car app and not the phone.
                .extend(CarAppExtender.Builder().setContentIntent(openOnCar).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // A Live Update: a chip in the status bar and a place at the top of the lock
            // screen. The system refuses one that is colorized.
            builder.setRequestPromotedOngoing(true)
            distance?.let { builder.setShortCriticalText(it) }
            notice.progress?.let { builder.setStyle(progressStyle(it)) }
        } else {
            builder.setColorized(true)
            notice.progress?.let { builder.setProgress(PROGRESS_STEPS, it, false) }
        }
        return builder
    }

    private fun headline(distance: String?): String =
        when {
            distance == null -> localized.getString(notice.title)
            notice.title == R.string.off_route -> localized.getString(R.string.off_route_by, distance)
            else -> localized.getString(R.string.notice_turn, distance, localized.getString(notice.title))
        }

    private fun roadLine(): String? {
        val line = alertLine(notice) ?: return null
        val distance = line.distance ?: return localized.getString(line.text)
        val said = localized.getString(line.text, written(distance))
        return line.toll?.let { "$said · ${tollDetail(localized, it)}" } ?: said
    }

    private fun progressStyle(progress: Int): NotificationCompat.ProgressStyle =
        NotificationCompat
            .ProgressStyle()
            .addProgressSegment(
                NotificationCompat.ProgressStyle.Segment(PROGRESS_STEPS).setColor(routeColorOnNavy(notice.clearColors).toArgb()),
            ).setProgress(progress)

    /** Arrival and distance left, or the distance alone when no time is known. */
    private fun tripLine(): String? {
        val left = notice.left?.let { localized.getString(R.string.remaining, written(it)) } ?: return null
        val minute = notice.arrival ?: return left
        val locale = localized.resources.configuration.locales[0]
        val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm")
        return localized
            .getString(R.string.notice_arrival, formatClock(minute, notice.arrivalZone ?: ZoneId.systemDefault(), locale, pattern), left)
    }

    private fun written(distance: ShownDistance): String = formatShown(distance, localized.resources.configuration.locales[0])

    private fun badge(
        @DrawableRes icon: Int,
    ): Bitmap? {
        val wanted = icon to routeColorOnNavy(notice.clearColors).toArgb()
        badge?.takeIf { it.first == wanted }?.let { return it.second }
        return drawBadge(icon, wanted.second).also { badge = wanted to it }
    }

    /** The sign large and in color: the status bar draws it in one color, the card does not. */
    private fun drawBadge(
        @DrawableRes icon: Int,
        @ColorInt color: Int,
    ): Bitmap? {
        val sign = ContextCompat.getDrawable(context, icon)?.mutate() ?: return null
        val size = context.resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width)
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, circle)
        val margin = size / BADGE_MARGIN_SHARE
        sign.setTint(Navy.toArgb())
        sign.setBounds(margin, margin, size - margin, size - margin)
        sign.draw(canvas)
        return bitmap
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
