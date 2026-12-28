package app.drawnway.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import app.drawnway.Problem
import app.drawnway.core.isUsableAccuracy

private const val TAG = "LocationSource"
private const val INTERVAL_MS = 1_000L

/** With no position good enough from the satellites for this long, the other ways to find one are asked too. */
internal const val FALLBACK_AFTER_MS = 5_000L

/** How long to wait before each help to a receiver that finds nothing: at 5, 20 and 60 seconds, then each minute. */
private val HELP_WAITS_MS = longArrayOf(5_000, 15_000, 40_000)
private const val HELP_EVERY_MS = 60_000L

/** The wait before the next help, after as many as were [given]. */
internal fun helpWaitMs(given: Int): Long = HELP_WAITS_MS.getOrElse(given) { HELP_EVERY_MS }

/**
 * Whether the positions are also asked for anew. Not in the first minute: a cold receiver needs about
 * half of one without a break to read where the satellites are, and starting over would lose that.
 */
internal fun asksAnew(given: Int): Boolean = given >= HELP_WAITS_MS.size

/**
 * Position updates straight from the platform's location service, with no Google Play
 * services, so the app also runs on devices without them.
 *
 * The receiver searches by itself for as long as positions are asked for. What makes it find
 * them sooner is knowing where the satellites are and what time it is: with no position for a
 * while the system is asked to fetch both again, until one comes.
 *
 * Indoors or between tall buildings the satellites may not be enough. Then the position the system
 * puts together, from Wi-Fi and cell towers too, stands in until the satellites are back.
 */
class LocationSource(
    private val context: Context,
    /** Told when positions start and stop being asked for, on the thread that does it. */
    private val onListening: (Boolean) -> Unit = {},
) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listener: LocationListenerCompat? = null
    private val handler = Handler(Looper.getMainLooper())
    private val help = Runnable(::helpReceiver)
    private var helped = 0
    private val fallBack = Runnable(::askSystem)
    private var standIn: LocationListenerCompat? = null
    private var receiver: ((Location) -> Unit)? = null

    fun isEnabled(): Boolean = LocationManagerCompat.isLocationEnabled(manager)

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Starts updates about once per second. Returns false when it cannot. */
    fun start(onFix: (Location) -> Unit): Boolean {
        stop()
        val able = isEnabled() && hasPermission() && manager.allProviders.contains(LocationManager.GPS_PROVIDER)
        val created =
            LocationListenerCompat { location ->
                helped = 0
                waitToHelp()
                if (location.isUsable()) waitToFallBack()
                onFix(location)
            }
        if (!able || !request(LocationManager.GPS_PROVIDER, created)) return false
        listener = created
        receiver = onFix
        helped = 0
        waitToHelp()
        waitToFallBack()
        onListening(true)
        return true
    }

    /** The satellites see the vehicle: whatever stood in for them goes, and the wait starts over. */
    private fun waitToFallBack() {
        handler.removeCallbacks(fallBack)
        standIn?.let(::remove)
        standIn = null
        if (listener != null) handler.postDelayed(fallBack, FALLBACK_AFTER_MS)
    }

    private fun askSystem() {
        val onFix = receiver ?: return
        // Older systems have no such provider without Google Play services.
        val known = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.allProviders.contains(LocationManager.FUSED_PROVIDER)
        if (!known || standIn != null) return
        val created = LocationListenerCompat { location -> if (standIn != null) onFix(location) }
        if (request(LocationManager.FUSED_PROVIDER, created)) {
            standIn = created
            Log.i(TAG, "No position from the satellites for a while: the system's own is used until they are back")
        }
    }

    private fun request(
        provider: String,
        updates: LocationListenerCompat,
    ): Boolean {
        val request =
            LocationRequestCompat
                .Builder(INTERVAL_MS)
                .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
                .setMinUpdateIntervalMillis(INTERVAL_MS)
                .build()
        return try {
            LocationManagerCompat.requestLocationUpdates(
                manager,
                provider,
                request,
                ContextCompat.getMainExecutor(context),
                updates,
            )
            true
        } catch (e: SecurityException) {
            // The permission was taken away between the check and the request.
            Log.w(TAG, "Location updates were refused", e)
            false
        }
    }

    fun stop() {
        val current = listener ?: return
        listener = null
        receiver = null
        handler.removeCallbacks(help)
        handler.removeCallbacks(fallBack)
        standIn?.let(::remove)
        standIn = null
        remove(current)
        onListening(false)
    }

    private fun remove(updates: LocationListenerCompat) {
        try {
            LocationManagerCompat.removeUpdates(manager, updates)
        } catch (e: SecurityException) {
            // Without the permission there are no updates left to remove.
            Log.w(TAG, "Location updates could not be removed", e)
        }
    }

    private fun waitToHelp() {
        handler.removeCallbacks(help)
        // A position handled after the updates were stopped starts nothing again.
        if (listener != null) handler.postDelayed(help, helpWaitMs(helped))
    }

    private fun helpReceiver() {
        val current = listener ?: return
        val satellites = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "force_psds_injection" else "force_xtra_injection"
        try {
            // A device that knows neither command leaves it at that.
            manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_time_injection", null)
            manager.sendExtraCommand(LocationManager.GPS_PROVIDER, satellites, null)
            Log.i(TAG, "No position for a while: fresh satellite data asked for")
        } catch (e: SecurityException) {
            Log.w(TAG, "Fresh satellite data was refused", e)
        }
        helped += 1
        if (asksAnew(helped)) {
            remove(current)
            // Refused, as with location just turned off: the next help asks again.
            request(LocationManager.GPS_PROVIDER, current)
        }
        waitToHelp()
    }
}

/** Whether a trip can use it. One that does not say how vague it is is used too. */
internal fun Location.isUsable(): Boolean = !hasAccuracy() || isUsableAccuracy(accuracy.toDouble())

/** Why updates of the position could not be asked for. */
internal fun LocationSource.whyNotListening(): Problem = locationProblem(hasPermission(), isEnabled(), otherwise = Problem.NoGps)

/** Why there is no position to leave from. */
internal fun LocationSource.whyNowhere(): Problem = locationProblem(hasPermission(), isEnabled(), otherwise = Problem.NoPosition)

/** What the driver has to change first, or [otherwise] with nothing to change. */
internal fun locationProblem(
    permitted: Boolean,
    enabled: Boolean,
    otherwise: Problem,
): Problem =
    when {
        !permitted -> Problem.NoLocation
        !enabled -> Problem.LocationOff
        else -> otherwise
    }
