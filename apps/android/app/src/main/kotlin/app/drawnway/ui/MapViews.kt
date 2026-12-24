package app.drawnway.ui

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView

/**
 * Runs [work] while the app can be seen, the small window included, and stops it when it cannot.
 * Started again, it begins with the newest position. Guidance runs in the service and not here.
 */
internal suspend fun LifecycleOwner.whileShown(work: suspend CoroutineScope.() -> Unit) = repeatOnLifecycle(Lifecycle.State.STARTED, work)

/** The library drops the tiles it can do without when the device runs out of memory, once it is told. */
@Composable
private fun MapMemory(mapView: MapView) {
    DisposableEffect(mapView) {
        val app = mapView.context.applicationContext
        val callbacks =
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                @Deprecated("The system calls onTrimMemory in its place from Android 14 on")
                override fun onLowMemory() = mapView.onLowMemory()

                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) mapView.onLowMemory()
                }
            }
        app.registerComponentCallbacks(callbacks)
        onDispose { app.unregisterComponentCallbacks(callbacks) }
    }
}

@Composable
private fun MapLifecycle(mapView: MapView) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> mapView.onStart()
                    Lifecycle.Event.ON_RESUME -> mapView.onResume()
                    Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                    Lifecycle.Event.ON_STOP -> mapView.onStop()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            // Taken off a screen that is still shown, the map is wound down in order first.
            val state = lifecycle.currentState
            if (state.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (state.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }
}

/**
 * Whether the map draws into a texture. A window on a private display, as on the car screen,
 * needs it: the surface of its own the map draws on otherwise does not always reach such a display.
 */
internal val LocalMapOnTexture = staticCompositionLocalOf { false }

/** The map of the library, tied to the life of the screen. */
@Composable
internal fun rememberMapView(context: Context): MapView {
    val onTexture = LocalMapOnTexture.current
    val mapView =
        remember {
            MapLibre.getInstance(context)
            // The library's own button for the map sources is too small to hit. The credit does its job.
            val options = MapLibreMapOptions.createFromAttributes(context).attributionEnabled(false).textureMode(onTexture)
            MapView(context, options).apply { onCreate(null) }
        }
    // Given up in the reverse order: a map that was destroyed must not be told of memory.
    MapLifecycle(mapView)
    MapMemory(mapView)
    return mapView
}
