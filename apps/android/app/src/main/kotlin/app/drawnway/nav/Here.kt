package app.drawnway.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import app.drawnway.core.Point
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val HERE_LIMIT_MS = 8_000L

/**
 * Where the device is now, asked once: the start of a route that is not being driven yet.
 * Null without the permission, with location off, or when no position comes in time. With
 * [approximate] a position good enough to center a map will do, from whatever provider is allowed.
 */
@Suppress("MissingPermission") // Checked first: without it nothing is asked.
internal suspend fun herePoint(
    context: Context,
    approximate: Boolean = false,
): Point? {
    val precise = context.isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
    val granted = precise || (approximate && context.isGranted(Manifest.permission.ACCESS_COARSE_LOCATION))
    val manager = context.getSystemService(LocationManager::class.java)
    if (!granted || manager == null || !LocationManagerCompat.isLocationEnabled(manager)) return null
    val providers = manager.getProviders(true)
    val provider =
        providers.firstOrNull { it == LocationManager.GPS_PROVIDER }
            ?: providers.firstOrNull { approximate && it != LocationManager.PASSIVE_PROVIDER }
            ?: return null
    val fresh =
        withTimeoutOrNull(HERE_LIMIT_MS) {
            suspendCancellableCoroutine<Location?> { waiting ->
                val signal = CancellationSignal()
                waiting.invokeOnCancellation { signal.cancel() }
                LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) { location ->
                    if (waiting.isActive) waiting.resume(location)
                }
            }
        }
    return (fresh ?: manager.getLastKnownLocation(provider))?.let { Point(it.latitude, it.longitude) }
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
