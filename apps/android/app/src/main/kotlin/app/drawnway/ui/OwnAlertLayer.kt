package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.R
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

private const val SOURCE = "dw-own"
private const val IMAGE = "dw-own"
private const val FROM_ZOOM = 13f

/** Draws the places the driver marked, all with one small sign. */
@Composable
internal fun OwnAlertLayer(style: Style?) {
    val context = LocalContext.current
    val own = LocalOwnAlerts.current
    val alerts = if (own.on) own.alerts else emptyList()
    LaunchedEffect(style, alerts) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(SOURCE) == null) {
            ContextCompat.getDrawable(context, R.drawable.ic_map_own)?.let { loaded.addImage(IMAGE, it.toBitmap()) }
            loaded.addSource(GeoJsonSource(SOURCE))
            val layer =
                SymbolLayer("dw-own-layer", SOURCE).withProperties(
                    PropertyFactory.iconImage(IMAGE),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                )
            layer.minZoom = FROM_ZOOM
            loaded.addUnderProblems(layer)
        }
        val features = alerts.map { Feature.fromGeometry(Point.fromLngLat(it.lng, it.lat)) }
        loaded.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}
