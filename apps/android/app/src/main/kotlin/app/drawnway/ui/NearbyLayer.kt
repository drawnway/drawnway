package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.NearbyState
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import kotlin.math.hypot
import org.maplibre.geojson.Point as GeoPoint

private const val SOURCE = "dw-nearby"
internal const val NEARBY_LAYER = "dw-nearby-layer"
private const val ICON = "icon"

/** Where in the list the place of a sign is. */
internal const val NEARBY_PLACE = "place"

private const val SIZE = "size"

/** How much larger the place picked is drawn than the others. */
private const val PICKED_SIZE = 1.6f

/** Some hundred meters. The tap is on a sign already: this only tells it from a list that has changed since. */
private const val SAME_PLACE_DEG = 0.001

/** The open list and the place picked from it. Handed to the map this way, past a function that can take no more. */
internal val LocalNearby = compositionLocalOf { NearbyState() }

/** What a tap on the sign of one of them does: the same as on its row in the list. */
internal val LocalNearbyPick = compositionLocalOf<(NearbyPlace) -> Unit> { {} }

/** The places on the map of [state] and what a tap on one does. */
internal fun providedNearby(
    state: UiState,
    nearby: NearbyActions,
) = arrayOf(LocalNearby provides state.nearby.of(state.route), LocalNearbyPick provides nearby.focus)

/**
 * The one of these places whose sign is at [at]: a tile keeps a position a little rounded. Two may be
 * at one spot, as a car park and its chargers: [index] is the one the sign was drawn for.
 */
internal fun List<NearbyPlace>.signedAt(
    at: Point,
    index: Int?,
): NearbyPlace? {
    fun NearbyPlace.off(): Double = hypot(position.lat - at.lat, position.lng - at.lng)
    val drawn = index?.let(::getOrNull)?.takeIf { it.off() < SAME_PLACE_DEG }
    return drawn ?: minByOrNull { it.off() }?.takeIf { it.off() < SAME_PLACE_DEG }
}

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
                SymbolLayer(NEARBY_LAYER, SOURCE).withProperties(
                    PropertyFactory.iconImage(Expression.get(ICON)),
                    PropertyFactory.iconSize(Expression.get(SIZE)),
                    PropertyFactory.symbolSortKey(Expression.get(SIZE)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        val features =
            places.mapIndexed { index, place ->
                Feature.fromGeometry(GeoPoint.fromLngLat(place.position.lng, place.position.lat)).apply {
                    addStringProperty(ICON, place.kind.image())
                    addNumberProperty(NEARBY_PLACE, index)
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
