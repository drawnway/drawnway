package app.drawnway.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.location.LocationManagerCompat
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.deviceCountry
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import java.util.Locale
import org.maplibre.geojson.Point as GeoPoint

/** Where a map is looked at from: the middle of it and how close. */
internal data class SeenFrom(
    val lat: Double,
    val lng: Double,
    val zoom: Double,
)

private const val STORE = "map_view"
private const val KEY_LAST = "last"
private const val HERE_ZOOM = 14.0
private const val HERE = "dw-here"
private const val HERE_RADIUS = 8f
private const val HERE_RING = 4f
private const val HERE_COLOR = "#0F766E"
private const val FIELDS = 3
private const val MAX_LAT = 85.0
private const val MAX_LNG = 180.0
private const val MAX_ZOOM = 22.0

internal fun encodeView(view: SeenFrom): String = String.format(Locale.ROOT, "%.4f,%.4f,%.2f", view.lat, view.lng, view.zoom)

/** What [encodeView] wrote, or null for a text that is no view of the Earth. */
internal fun decodeView(text: String?): SeenFrom? {
    val numbers = text?.split(',')?.mapNotNull(String::toDoubleOrNull).orEmpty()
    if (numbers.size != FIELDS) return null
    val (lat, lng, zoom) = numbers
    // A map not yet put anywhere is looked at from no height at all.
    val known = lat in -MAX_LAT..MAX_LAT && lng in -MAX_LNG..MAX_LNG && zoom > 0.0 && zoom <= MAX_ZOOM
    return if (known) SeenFrom(lat, lng, zoom) else null
}

/**
 * Where the map opens with no route: at the last place the device knew, then at what was looked
 * at last, then at the country of the device. Never the whole world when one of them is known.
 */
internal fun startView(
    lastKnown: Point?,
    lastSeen: SeenFrom?,
    country: SeenFrom?,
): SeenFrom? = lastKnown?.let { SeenFrom(it.lat, it.lng, HERE_ZOOM) } ?: lastSeen ?: country

/** What the map of the app showed last, known at once, or else what [startView] finds. For a map opened over it. */
internal fun Context.viewLeft(): SeenFrom? =
    decodeView(getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(KEY_LAST, null))
        ?: startView(lastKnownPoint(), null, countryView(deviceCountry(this)))

/** Why the driver was not found on the map. */
@StringRes
private fun Context.whyNotLocated(): Int {
    val manager = getSystemService(LocationManager::class.java)
    val allowed =
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    return when {
        manager == null || !LocationManagerCompat.isLocationEnabled(manager) -> R.string.locate_off
        !allowed -> R.string.locate_not_allowed
        else -> R.string.locate_none
    }
}

private fun MapLibreMap.view(): SeenFrom? {
    val at = cameraPosition
    return at.target?.let { SeenFrom(it.latitude, it.longitude, at.zoom) }
}

/**
 * Opens the map around the driver, keeps what was last looked at for the next time, and goes
 * back to the driver each time [PlaceTarget.locate] grows.
 */
@Composable
internal fun MapStart(
    map: MapLibreMap?,
    style: Style?,
    target: PlaceTarget,
) {
    val context = LocalContext.current
    val store = remember(context) { context.getSharedPreferences(STORE, Context.MODE_PRIVATE) }
    // The map is a new one after a rotation, and opens where the one before was left.
    var placed by remember(map) { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf(false) }
    var here by remember { mutableStateOf<Point?>(null) }
    LaunchedEffect(map, target.atRest) {
        val resting = map?.takeIf { target.atRest && !placed } ?: return@LaunchedEffect
        placed = true
        val left = decodeView(store.getString(KEY_LAST, null)).takeIf { opened }
        opened = true
        if (left != null) {
            resting.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(left.lat, left.lng), left.zoom))
            here = context.lastKnownPoint()
            return@LaunchedEffect
        }
        startView(context.lastKnownPoint(), decodeView(store.getString(KEY_LAST, null)), countryView(deviceCountry(context)))?.let {
            resting.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lng), it.zoom))
        }
        val before = resting.cameraPosition
        val found = herePoint(context, approximate = true) ?: return@LaunchedEffect
        here = found
        // The position can take seconds to come: the driver may have moved the map by then.
        if (resting.cameraPosition == before) {
            resting.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(found.lat, found.lng), HERE_ZOOM))
        }
    }
    val looking by rememberUpdatedState(target.focus to target.atRest)
    LaunchedEffect(map, target.locate) {
        if (map == null || target.locate == 0) return@LaunchedEffect
        val before = looking
        val fresh = herePoint(context, approximate = true)
        if (fresh == null) Toast.makeText(context, context.whyNotLocated(), Toast.LENGTH_LONG).show()
        val found = fresh ?: context.lastKnownPoint() ?: return@LaunchedEffect
        here = found
        // It can take seconds to come: a place or a route opened by then keeps the map.
        if (looking != before) return@LaunchedEffect
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(found.lat, found.lng), PLACE_ZOOM), PLACE_MOVE_MS)
    }
    LaunchedEffect(style, here, target.atRest) { style?.showHere(here.takeIf { target.atRest }) }
    DisposableEffect(map, target.atRest) {
        val keep =
            MapLibreMap.OnCameraIdleListener {
                // A new map rests at the whole world before it is put anywhere: that is no view to come back to.
                map
                    ?.takeIf { placed }
                    ?.view()
                    ?.takeIf { it.zoom > 0.0 }
                    ?.let { store.edit().putString(KEY_LAST, encodeView(it)).apply() }
            }
        val resting = map?.takeIf { target.atRest }
        resting?.addOnCameraIdleListener(keep)
        onDispose { resting?.removeOnCameraIdleListener(keep) }
    }
}

/** A dot where the driver is, before a trip. The trip has the vehicle for it. */
private fun Style.showHere(here: Point?) {
    val source =
        getSourceAs<GeoJsonSource>(HERE) ?: run {
            // Nothing is added to the map before there is something to show on it.
            if (here == null) return
            GeoJsonSource(HERE).also {
                addSource(it)
                addLayer(
                    CircleLayer(HERE, HERE).withProperties(
                        PropertyFactory.circleRadius(HERE_RADIUS),
                        PropertyFactory.circleColor(HERE_COLOR),
                        PropertyFactory.circleStrokeWidth(HERE_RING),
                        PropertyFactory.circleStrokeColor("#FFFFFF"),
                    ),
                )
            }
        }
    val dots = listOfNotNull(here).map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
    source.setGeoJson(FeatureCollection.fromFeatures(dots))
}
