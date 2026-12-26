package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.NearbyState
import app.drawnway.R
import app.drawnway.core.NearbyKind
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point as GeoPoint

private const val SOURCE = "dw-nearby"
private const val ICON = "icon"

private const val SIZE = "size"

/** How much larger the place picked is drawn than the others. */
private const val PICKED_SIZE = 1.6f

/** The open list and the place picked from it. Handed to the map this way, past a function that can take no more. */
internal val LocalNearby = compositionLocalOf { NearbyState() }

@Composable
internal fun NearbyLayer(
    style: Style?,
    nearby: NearbyState,
) {
    val places = nearby.places
    val picked = nearby.focus
    val context = LocalContext.current
    LaunchedEffect(style, places, picked) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(SOURCE) == null) {
            NearbyKind.entries.forEach { kind ->
                ContextCompat.getDrawable(context, kind.icon())?.toBitmap()?.let { loaded.addImage(kind.image(), it) }
            }
            loaded.addSource(GeoJsonSource(SOURCE))
            loaded.addLayer(
                SymbolLayer("dw-nearby-layer", SOURCE).withProperties(
                    PropertyFactory.iconImage(Expression.get(ICON)),
                    PropertyFactory.iconSize(Expression.get(SIZE)),
                    PropertyFactory.symbolSortKey(Expression.get(SIZE)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        val features =
            places.map { place ->
                Feature.fromGeometry(GeoPoint.fromLngLat(place.position.lng, place.position.lat)).apply {
                    addStringProperty(ICON, place.kind.image())
                    addNumberProperty(SIZE, if (place == picked) PICKED_SIZE else 1f)
                }
            }
        loaded.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

private fun NearbyKind.image(): String = "$SOURCE-$name"

private fun NearbyKind.icon(): Int =
    when (this) {
        NearbyKind.FUEL -> R.drawable.ic_map_fuel
        NearbyKind.CHARGING -> R.drawable.ic_map_charging
        NearbyKind.PARKING -> R.drawable.ic_map_parking
        NearbyKind.FOOD -> R.drawable.ic_map_food
    }
