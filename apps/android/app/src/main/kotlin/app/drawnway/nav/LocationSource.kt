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

private const val TAG = "LocationSource"
private const val INTERVAL_MS = 1_000L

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
 */
class LocationSource(
    private val context: Context,
) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listener: LocationListenerCompat? = null
    private val handler = Handler(Looper.getMainLooper())
    private val help = Runnable(::helpReceiver)
    private var helped = 0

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
                onFix(location)
            }
        if (!able || !request(created)) return false
        listener = created
        helped = 0
        waitToHelp()
        return true
    }

    private fun request(updates: LocationListenerCompat): Boolean {
        val request =
            LocationRequestCompat
                .Builder(INTERVAL_MS)
                .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
                .setMinUpdateIntervalMillis(INTERVAL_MS)
                .build()
        return try {
            LocationManagerCompat.requestLocationUpdates(
                manager,
                LocationManager.GPS_PROVIDER,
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
        handler.removeCallbacks(help)
        remove(current)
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
            request(current)
        }
        waitToHelp()
    }
}
