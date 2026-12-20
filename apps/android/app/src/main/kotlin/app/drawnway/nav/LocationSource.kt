package app.drawnway.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat

/**
 * Position updates straight from the platform's location service, with no Google Play
 * services, so the app also runs on devices without them.
 */
class LocationSource(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listener: LocationListenerCompat? = null

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Starts updates about once per second. Returns false when it cannot. */
    fun start(onFix: (Location) -> Unit): Boolean {
        stop()
        if (!hasPermission() || !manager.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            return false
        }
        val request = LocationRequestCompat.Builder(1_000)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(1_000)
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
        } catch (_: SecurityException) {
            // The permission was taken away between the check and the request.
            false
        }
    }

    fun stop() {
        val current = listener ?: return
        listener = null
        try {
            LocationManagerCompat.removeUpdates(manager, current)
        } catch (_: SecurityException) {
            // Without the permission there are no updates left to remove.
        }
    }
}
