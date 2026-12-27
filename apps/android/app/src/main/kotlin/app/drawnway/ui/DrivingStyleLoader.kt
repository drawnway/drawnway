package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

internal const val ROUTE_ONLY_STYLE = "asset://styles/route-only.json"
private const val STYLE_LOAD_TIMEOUT_MS = 5_000L

/** Closer than this there is nothing more to see, only an empty screen. */
internal const val CLOSEST_ZOOM = 20.0

/** Gives the renderer a chance to use its cached style, even when offline. */
internal suspend fun <T : Any> loadDrivingStyle(
    preferred: String,
    load: suspend (String) -> T?,
): T? {
    if (preferred == ROUTE_ONLY_STYLE) return load(ROUTE_ONLY_STYLE)
    val loaded = withTimeoutOrNull(STYLE_LOAD_TIMEOUT_MS) { load(preferred) }
    if (loaded != null) return loaded
    // Let MapLibre finish dispatching the failed request before installing its replacement.
    yield()
    // A late failure of the request just replaced can still end the first try. The bundled
    // style needs no network, so one more try is cheap and keeps the route on the map.
    return load(ROUTE_ONLY_STYLE) ?: load(ROUTE_ONLY_STYLE)
}

/**
 * The style at [url] on [map], once it is there and [prepare] has added what it needs. The map throws when a style is
 * touched after another was asked for, so each belongs to the map and the address it was asked with: with either
 * changed it is gone in that same pass, before anything can draw on it.
 */
@Composable
internal fun rememberDrivingStyle(
    map: MapLibreMap?,
    view: MapView,
    url: String,
    prepare: (Style) -> Unit = {},
): Style? {
    var style by remember(map, url) { mutableStateOf<Style?>(null) }
    LaunchedEffect(map, url) {
        val ready = map ?: return@LaunchedEffect
        val loaded = loadDrivingStyle(url) { uri -> ready.awaitStyle(view, uri) } ?: return@LaunchedEffect
        prepare(loaded)
        style = loaded
    }
    return style
}

/** The style at [uri], with the pictures it asks for by name. Null when it cannot be read. */
internal suspend fun MapLibreMap.awaitStyle(
    view: MapView,
    uri: String,
): Style? {
    val result = CompletableDeferred<Style?>()
    val failure = MapView.OnDidFailLoadingMapListener { result.complete(null) }
    view.addOnDidFailLoadingMapListener(failure)
    return try {
        setStyle(Style.Builder().fromUri(uri)) { result.complete(it) }
        result.await()?.also {
            val density = view.resources.displayMetrics.density
            addRoadNumberImage(it, density)
            addOneWayImage(it, density)
        }
    } finally {
        view.removeOnDidFailLoadingMapListener(failure)
        result.cancel()
    }
}
