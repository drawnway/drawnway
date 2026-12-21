package app.drawnway.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat

private const val TAG = "LocationSource"
private const val INTERVAL_MS = 1_000L

/**
 * Position updates straight from the platform's location service, with no Google Play
 * services, so the app also runs on devices without them.
 */
class LocationSource(
    private val context: Context,
) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listener: LocationListenerCompat? = null

    fun isEnabled(): Boolean = LocationManagerCompat.isLocationEnabled(manager)

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Starts updates about once per second. Returns false when it cannot. */
    fun start(onFix: (Location) -> Unit): Boolean {
        stop()
        if (!isEnabled() || !hasPermission() || !manager.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            return false
        }
        val request =
            LocationRequestCompat
                .Builder(INTERVAL_MS)
                .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
                .setMinUpdateIntervalMillis(INTERVAL_MS)
                .build()
        val created = LocationListenerCompat { location -> onFix(location) }
        return try {
            LocationManagerCompat.requestLocationUpdates(
                manager,
                LocationManager.GPS_PROVIDER,
                request,
                ContextCompat.getMainExecutor(context),
                created,
            )
            listener = created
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
        try {
            LocationManagerCompat.removeUpdates(manager, current)
        } catch (e: SecurityException) {
            // Without the permission there are no updates left to remove.
            Log.w(TAG, "Location updates could not be removed", e)
        }
    }
}
