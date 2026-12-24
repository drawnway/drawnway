package app.drawnway

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Binder
import android.os.Build
import android.util.Log
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private const val TAG = "NavigationService"

/**
 * Bound while a screen needs the session, started only for a trip. This lets the driver
 * close and reopen the screen without creating a second GPS listener or speech engine.
 */
class NavigationService : Service() {
    private val scope = MainScope()
    private val deviceLocales by lazy { MutableStateFlow(resources.configuration.locales.toLanguageTags()) }
    private var updates: Job? = null
    private val roadAlerts by lazy { RoadAlertNotifier(this) }
    internal val session by lazy { DriveSession(application, scope, PreferenceStore(this).read()) }

    internal inner class LocalBinder : Binder() {
        val service: NavigationService get() = this@NavigationService
    }

    override fun onBind(intent: Intent): Binder = LocalBinder()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        deviceLocales.value = newConfig.locales.toLanguageTags()
        // The screen may be gone during a trip, so the voice follows the device language from here.
        session.syncLanguage()
    }

    /**
     * Swiping the app away closes it, and the trip with it. Leaving it any other way keeps the trip
     * in the background. One closed by a slip is offered again when the app opens. A trip on the
     * screen of the car goes on: there the phone app is not what the driver looks at.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!session.onCarScreen.value) endTrip(offerAgain = true)
    }

    /** Called from the visible activity, after the permission dialog has closed. */
    internal fun requestStart() {
        // A drive with no route starts from the start screen, every other one from an open route.
        if (!session.state.value.phase
                .canStart(session.freeNext)
        ) {
            return
        }
        if (!session.hasLocationPermission()) {
            session.startFailed(Problem.NoLocation)
            return
        }
        // An arrival still waiting for its last prompt must not stop the service under the new trip.
        updates?.cancel()
        try {
            if (startForegroundService(Intent(this, NavigationService::class.java)) == null) {
                session.startFailed(Problem.NavigationStart)
            }
        } catch (failure: IllegalStateException) {
            startFailed(failure)
        } catch (failure: SecurityException) {
            startFailed(failure)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when {
            intent?.action == ACTION_STOP -> stopNavigation()

            intent?.action == ACTION_PAUSE -> session.pause()

            intent?.action == ACTION_RESUME -> session.resume()

            intent?.action == ACTION_MUTE -> session.choose { it.copy(muted = true) }

            intent?.action == ACTION_UNMUTE -> session.choose { it.copy(muted = false) }

            intent?.action == ACTION_DISMISS_ALERT -> roadAlerts.dismissed()

            session.state.value.phase == Phase.Driving -> Unit

            // Every other start goes foreground first, as the system requires. With no route
            // ready the first notice is missing, which releases the service again.
            else -> startNavigation()
        }
        // Route data lives in memory. A recreated process has no trip to resume.
        return START_NOT_STICKY
    }

    private fun startNavigation() {
        val preferences = session.state.value.preferences
        val localeTags = preferences.language?.tag ?: deviceLocales.value
        val notification = NavigationNotification(this, waitingNotice(preferences), localeTags)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification.build(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
            )
        } catch (failure: SecurityException) {
            if (!session.demoNext) return startFailed(failure)
            demoWithoutNotice(failure)
        } catch (failure: IllegalStateException) {
            if (!session.demoNext) return startFailed(failure)
            demoWithoutNotice(failure)
        }
        session.start()
        updates?.cancel()
        updates =
            scope.launch {
                val languageChanges =
                    launch {
                        notificationLocaleTags(session.state, deviceLocales).collect { notification.update(localeTags = it) }
                    }
                val alertChanges =
                    launch {
                        val tags = notificationLocaleTags(session.state, deviceLocales)
                        val seen = combine(session.onScreen, session.onCarScreen) { phone, car -> phone || car }
                        roadAlerts.follow(roadHeadsUps(session.state, session.drive, seen, tags))
                    }
                guidanceNotices(session.state, session.drive).collect { notification.update(notice = it) }
                // Nothing is ahead once the trip is over, so the alert goes before the last prompt ends.
                alertChanges.cancel()
                session.awaitArrivalSpeech()
                languageChanges.cancel()
                releaseForeground()
            }
    }

    internal fun stopNavigation() = endTrip(offerAgain = false)

    /** Ends the guidance because the car was given to another app. The trip is offered again. */
    internal fun yieldNavigation() = endTrip(offerAgain = true)

    private fun endTrip(offerAgain: Boolean) {
        updates?.cancel()
        session.stop(offerAgain)
        releaseForeground()
    }

    /**
     * A demo makes its own positions and is watched with the app open. When the system refuses
     * a location service, as it does with the device location off, the demo runs all the same,
     * only without the notification.
     */
    private fun demoWithoutNotice(failure: RuntimeException) {
        Log.i(TAG, "The demo runs with no foreground notification (${failure.javaClass.simpleName})")
    }

    private fun startFailed(failure: RuntimeException) {
        Log.w(TAG, "Navigation service start refused (${failure.javaClass.simpleName})")
        session.startFailed(if (session.hasLocationPermission()) Problem.NavigationStart else Problem.NoLocation)
        releaseForeground()
    }

    private fun releaseForeground() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        session.close()
        super.onDestroy()
    }
}
