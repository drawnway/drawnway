package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

internal const val ROUTE_ONLY_STYLE = "asset://styles/route-only.json"
private const val STYLE_LOAD_TIMEOUT_MS = 5_000L

/** A later try has the route off the map meanwhile, so it is given up sooner. */
private const val STYLE_RELOAD_TIMEOUT_MS = 2_000L

/**
 * How long the map with only the route stays before the whole one is tried again. A busy phone is why it was not
 * ready in time, so the first try comes soon. The route is gone for a moment at each one, so they are few.
 */
private val STYLE_AGAIN_MS = listOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L)

/** Closer than this there is nothing more to see, only an empty screen. */
internal const val CLOSEST_ZOOM = 20.0

/** Gives the renderer a chance to use its cached style, even when offline. */
internal suspend fun <T : Any> loadDrivingStyle(
    preferred: String,
    timeoutMs: Long = STYLE_LOAD_TIMEOUT_MS,
    load: suspend (String) -> T?,
): T? {
    if (preferred == ROUTE_ONLY_STYLE) return load(ROUTE_ONLY_STYLE)
    val loaded = withTimeoutOrNull(timeoutMs) { load(preferred) }
    if (loaded != null) return loaded
    // Let MapLibre finish dispatching the failed request before installing its replacement.
    yield()
    // A late failure of the request just replaced can still end the first try. The bundled
    // style needs no network, so one more try is cheap and keeps the route on the map.
    return load(ROUTE_ONLY_STYLE) ?: load(ROUTE_ONLY_STYLE)
}

/**
 * Keeps the best style there is on the map: the [preferred] one, or the one with only the route until a later try
 * brings it. [show] is given null before each try, as what is on the map cannot be drawn on after that. A later try
 * waits for [free]: a finger that draws on the map would lose what it has hold of.
 */
internal suspend fun <T : Any> keepDrivingStyle(
    preferred: String,
    load: suspend (String) -> T?,
    free: suspend () -> Unit = {},
    show: suspend (T?) -> Unit,
) {
    for (wait in listOf(0L) + STYLE_AGAIN_MS) {
        delay(wait)
        if (wait > 0) free()
        show(null)
        var last = ""
        val loaded =
            loadDrivingStyle(preferred, if (wait == 0L) STYLE_LOAD_TIMEOUT_MS else STYLE_RELOAD_TIMEOUT_MS) { uri ->
                last = uri
                load(uri)
            }
        show(loaded)
        if (loaded != null && last == preferred) return
    }
}

/**
 * The style at [url] on [map], once it is there and [prepare] has added what it needs. The map throws when a style is
 * touched after another was asked for, so each belongs to the map and the address it was asked with: with either
 * changed it is gone in that same pass, before anything can draw on it. It is not read again while the map is [held].
 */
@Composable
internal fun rememberDrivingStyle(
    map: MapLibreMap?,
    view: MapView,
    url: String,
    held: () -> Boolean = { false },
    prepare: (Style) -> Unit = {},
): Style? {
    var style by remember(map, url) { mutableStateOf<Style?>(null) }
    LaunchedEffect(map, url) {
        val ready = map ?: return@LaunchedEffect
        keepDrivingStyle(url, { uri -> ready.awaitStyle(view, uri) }, { snapshotFlow(held).first { !it } }) { loaded ->
            val drawnOn = style != null
            loaded?.let(prepare)
            style = loaded
            // What draws on the old style lets go of it when the screen is composed without it.
            if (drawnOn && loaded == null) repeat(2) { withFrameNanos { } }
        }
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
