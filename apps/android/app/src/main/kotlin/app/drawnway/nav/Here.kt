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
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val HERE_LIMIT_MS = 8_000L

/** What the system makes of Wi-Fi, phone masts and satellites together, and before Android 12 of the first two. */
private val ROUGH = listOf("fused", LocationManager.NETWORK_PROVIDER)

/** Asked at once, for the start of a route: under a roof the system may know well what the satellites never tell. */
private val PRECISE = listOf(LocationManager.GPS_PROVIDER, "fused")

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
    val asked =
        if (approximate) {
            // Indoors satellites give nothing for as long as one waits. Roughly will do, and the system knows it at once.
            listOfNotNull(ROUGH.firstOrNull { it in providers } ?: providers.firstOrNull { it == LocationManager.GPS_PROVIDER })
        } else {
            PRECISE.filter { it in providers }
        }
    val fresh = firstFix(context, manager, asked) { approximate || it.isUsable() }
    // The one asked may know only where the device was last week, and another where it was just now.
    if (fresh == null && approximate) return context.lastKnownPoint()
    val known = fresh ?: asked.mapNotNull(manager::getLastKnownLocation).maxByOrNull { it.elapsedRealtimeNanos }
    return known?.let { Point(it.latitude, it.longitude) }
}

/** The first position that is [good] of all [providers] at once, or the best of the others when none is in time. */
private suspend fun firstFix(
    context: Context,
    manager: LocationManager,
    providers: List<String>,
    good: (Location) -> Boolean,
): Location? {
    val others = mutableListOf<Location>()
    val found =
        withTimeoutOrNull(HERE_LIMIT_MS) {
            channelFlow { for (provider in providers) launch { currentLocation(context, manager, provider)?.let { send(it) } } }
                .firstOrNull { location -> good(location).also { if (!it) others += location } }
        }
    return found ?: others.minByOrNull { it.accuracy }
}

@Suppress("MissingPermission") // Checked by the caller.
private suspend fun currentLocation(
    context: Context,
    manager: LocationManager,
    provider: String,
): Location? =
    suspendCancellableCoroutine { waiting ->
        val signal = CancellationSignal()
        waiting.invokeOnCancellation { signal.cancel() }
        LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) { location ->
            if (waiting.isActive) waiting.resume(location)
        }
    }

/** The last position any provider had, with nothing asked of the GPS. */
@Suppress("MissingPermission") // Checked first: without it nothing is read.
internal fun Context.lastKnownPoint(): Point? {
    val allowed = isGranted(Manifest.permission.ACCESS_FINE_LOCATION) || isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
    val manager = getSystemService(LocationManager::class.java)?.takeIf { allowed } ?: return null
    return manager
        .getProviders(true)
        .mapNotNull(manager::getLastKnownLocation)
        .maxByOrNull { it.time }
        ?.let { Point(it.latitude, it.longitude) }
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
