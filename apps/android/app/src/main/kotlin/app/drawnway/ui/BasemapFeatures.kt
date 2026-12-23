package app.drawnway.ui

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature

/** Where the vector tiles of the map come from. */
internal const val BASEMAP = "basemap"

/**
 * The features of [layer] that [filter] takes, from every tile the map has. Main thread, as the
 * map asks, and thousands of them take tens of milliseconds: ask seldom. A filter by distance is
 * no way out, as the map finds nothing with one here.
 */
internal fun Style.featuresOf(
    layer: String,
    filter: Expression,
): List<Feature> = getSourceAs<VectorSource>(BASEMAP)?.querySourceFeatures(arrayOf(layer), filter).orEmpty()
