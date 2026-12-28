package app.drawnway.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.drawnway.R
import app.drawnway.core.Point
import java.util.Locale

/** The page of Google Maps on a phone takes no more stops than this. Its app takes all that a trip can have. */
private const val STOPS_ON_THE_PAGE = 3

/**
 * Google Maps at the very spot, where the driver sees whether the car park still exists. Not by its name: that finds
 * another one of the same chain, in another part of the city.
 */
internal fun googleMapsAt(point: Point): String =
    String.format(Locale.ROOT, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", point.lat, point.lng)

/** What the street looks like at a point. It opens in the app of Google Maps, or in the browser. */
internal fun streetViewAt(point: Point): String =
    String.format(Locale.ROOT, "https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=%.6f,%.6f", point.lat, point.lng)

/** The way Google Maps gives between the ends of a route, through its [stops], for the driver to compare by eye. */
internal fun googleRouteBetween(
    from: Point,
    to: Point,
    stops: List<Point>,
): String {
    val through = if (stops.isEmpty()) "" else stops.joinToString("%7C", prefix = "&waypoints=") { it.pair() }
    return "https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=${from.pair()}&destination=${to.pair()}$through"
}

private fun Point.pair(): String = String.format(Locale.ROOT, "%.6f,%.6f", lat, lng)

/** Opens [url] in the app of Google Maps, and says whether it is there. */
private fun Context.openInGoogleMaps(url: String): Boolean =
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).setPackage("com.google.android.apps.maps"))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

/** Opens the same trip in Google Maps, which may know of a street that changed. Nothing comes back from there. */
@Composable
internal fun CheckOnGoogle(
    line: List<Point>,
    stops: List<Point>,
) {
    if (line.size < 2) return
    val links = LocalUriHandler.current
    val context = LocalContext.current
    TextButton(
        onClick = {
            val url = googleRouteBetween(line.first(), line.last(), stops)
            when {
                context.openInGoogleMaps(url) -> Unit
                stops.size <= STOPS_ON_THE_PAGE -> links.openOrSay(url, context)
                else -> Toast.makeText(context, R.string.google_needs_app, Toast.LENGTH_LONG).show()
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.parking_check_google)) }
}
