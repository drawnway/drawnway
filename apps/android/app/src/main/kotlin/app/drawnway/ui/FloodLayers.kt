package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.R
import app.drawnway.WayFloods
import app.drawnway.core.FloodPlace
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

/** Where a tap finds the sign of a place that floods. */
internal const val FLOOD_SIGNS = "dw-floods-layer"
private const val AREAS = "dw-flood-areas"
private const val ROADS = "dw-flood-roads"
private const val SIGNS = "dw-floods"
private const val ROAD_OPACITY = 0.6f
private val FloodBlue = Color(0xFF0277BD)

/** What floods on the way shown or around the vehicle, while it rains hard there. */
internal val LocalFloods = compositionLocalOf<WayFloods?> { null }

/** The areas and the roads that flood, under the route, with a sign where the route enters them. */
@Composable
internal fun FloodLayers(
    style: Style?,
    shown: WayFloods?,
) {
    val context = LocalContext.current
    LaunchedEffect(style, shown) {
        val loaded = style ?: return@LaunchedEffect
        val places = shown?.floods?.places.orEmpty()
        val (areas, roads) = places.partition { it.isArea }
        showAreas(loaded, AREAS, areas.map { it.points }, FloodBlue, FloodBlue)
        showRoads(loaded, roads)
        // Nothing is added to the map before there is something to show on it.
        if (loaded.getSource(SIGNS) == null && places.isNotEmpty()) {
            ContextCompat.getDrawable(context, R.drawable.ic_map_flood)?.toBitmap()?.let { loaded.addImage(SIGNS, it) }
            loaded.addSource(GeoJsonSource(SIGNS))
            loaded.addLayer(
                SymbolLayer(FLOOD_SIGNS, SIGNS).withProperties(
                    PropertyFactory.iconImage(SIGNS),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        val signs =
            shown
                ?.floods
                ?.entered
                .orEmpty()
                .map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
        loaded.getSourceAs<GeoJsonSource>(SIGNS)?.setGeoJson(FeatureCollection.fromFeatures(signs))
    }
}

private fun showRoads(
    style: Style,
    roads: List<FloodPlace>,
) {
    if (style.getSource(ROADS) == null) {
        if (roads.isEmpty()) return
        style.addSource(GeoJsonSource(ROADS))
        style.addUnderRoute(
            LineLayer(ROADS, ROADS).withProperties(
                PropertyFactory.lineColor(FloodBlue.toArgb()),
                PropertyFactory.lineWidth(besideRouteWidth()),
                PropertyFactory.lineOpacity(ROAD_OPACITY),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            ),
        )
    }
    val lines =
        roads.filter { it.points.size > 1 }.map { road ->
            Feature.fromGeometry(LineString.fromLngLats(road.points.map { GeoPoint.fromLngLat(it.lng, it.lat) }))
        }
    style.getSourceAs<GeoJsonSource>(ROADS)?.setGeoJson(FeatureCollection.fromFeatures(lines))
}

/** Says that the way shown or the area around floods while it rains hard, and who told of the places and of the rain. */
@Composable
internal fun FloodRow(shown: WayFloods?) {
    val floods = shown?.floods ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SignPicture(R.drawable.ic_map_flood, Modifier.size(32.dp))
            Text(
                if (shown.around) {
                    stringResource(R.string.floods_around)
                } else {
                    pluralStringResource(R.plurals.floods_on_way, floods.ahead.size, floods.ahead.size)
                },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        // The licences of the places, of the warnings and of the forecast ask for their names.
        floods.sources.forEach { SourceLink("${it.name}, ${it.date}", it.site) }
        shown.agencies.forEach { SourceLink(it.agency, it.site) }
        if (shown.byForecast) SourceLink(stringResource(R.string.weather_credit), FORECAST_SITE)
    }
}
