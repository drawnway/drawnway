package app.drawnway.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

internal const val ROUTE_ONLY_STYLE = "asset://styles/route-only.json"
private const val STYLE_LOAD_TIMEOUT_MS = 5_000L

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

internal suspend fun MapLibreMap.awaitStyle(
    view: MapView,
    uri: String,
): Style? {
    val result = CompletableDeferred<Style?>()
    val failure = MapView.OnDidFailLoadingMapListener { result.complete(null) }
    view.addOnDidFailLoadingMapListener(failure)
    return try {
        setStyle(Style.Builder().fromUri(uri)) { result.complete(it) }
        result.await()
    } finally {
        view.removeOnDidFailLoadingMapListener(failure)
        result.cancel()
    }
}
