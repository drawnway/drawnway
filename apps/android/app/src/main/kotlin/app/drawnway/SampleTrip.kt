package app.drawnway

import android.content.res.AssetManager
import android.util.Log
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.Locale

private const val SAMPLES = "samples"

/** The sample route of each country, by its code. The others see the one of Paris. */
private val SAMPLE_OF =
    mapOf(
        "BR" to "sao-paulo.gpx",
        "US" to "new-york.gpx",
        "ES" to "madrid.gpx",
        "MX" to "mexico-city.gpx",
        "CN" to "beijing.gpx",
        "JP" to "tokyo.gpx",
    )

/** The file of the sample for a phone set to [country]. Where the phone is has no part in it. */
internal fun sampleFor(country: String): String = "$SAMPLES/${SAMPLE_OF[country.uppercase(Locale.ROOT)] ?: "paris.gpx"}"

/**
 * The demo trip on a route that comes with the app. It opens over what the driver had open,
 * which is put back when the demo is over.
 */
internal class SampleTrip(
    private val state: StateFlow<UiState>,
    private val assets: AssetManager,
    private val openRoute: (RouteSource) -> Boolean,
) {
    /** Opens the sample and, once it is on the screen, has [start] drive it. Returns when all of it is over. */
    suspend fun show(start: () -> Unit) {
        val open = state.value.route
        // A way not saved could not be put back. It is a route already, so the demo drives that one.
        if (open != null && open.id == null && !open.sample) {
            if (state.value.phase == Phase.Ready) start()
            return
        }
        val before = open?.let { route -> route.id?.let { RouteSource.Saved(it, route.reversed, route.corrected) } }
        val bytes =
            try {
                assets.open(sampleFor(Locale.getDefault().country)).use { it.readBytes() }
            } catch (e: IOException) {
                Log.w("SampleTrip", "The sample route could not be read (${e.javaClass.simpleName})")
                return
            }
        if (!openRoute(RouteSource.Sample(bytes))) return
        val loaded = state.first { it.phase != Phase.Loading }
        if (loaded.route?.sample != true) return
        start()
        state.first { it.route?.sample != true }
        // Another route the driver opened meanwhile is the one they want.
        if (before != null && state.value.phase == Phase.Idle) openRoute(before)
    }
}
