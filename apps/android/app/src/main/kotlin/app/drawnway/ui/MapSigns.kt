package app.drawnway.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.R
import app.drawnway.core.Point
import kotlinx.coroutines.delay
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import kotlin.math.hypot
import org.maplibre.geojson.Point as GeoPoint

/** Every sign the app puts on the map, with its name. [layer] is where a tap finds it. */
internal enum class MapSign(
    @param:DrawableRes val icon: Int,
    @param:StringRes val title: Int,
    val layer: String,
    /** Of a layer with several signs, the image that is this one. */
    val image: String? = null,
) {
    Problem(R.drawable.ic_map_problem, R.string.sign_problem, "dw-problem-marks"),
    Camera(R.drawable.ic_map_camera, R.string.camera_ahead, "dw-cameras-layer"),
    RedLight(R.drawable.ic_map_red_light, R.string.red_light_ahead, "dw-red-lights-layer"),
    Zone(R.drawable.ic_map_zone, R.string.zone_title, "dw-zones-layer"),
    Crossing(R.drawable.ic_map_crossing, R.string.crossing_ahead, "dw-crossings-layer"),
    Bump(R.drawable.ic_map_bump, R.string.bump_ahead, "dw-bumps-layer"),
    Flood(R.drawable.ic_map_flood, R.string.flood_ahead, FLOOD_SIGNS),
    Light(R.drawable.ic_map_signal, R.string.sign_light, "dw-signals-layer"),
    Own(R.drawable.ic_map_own, R.string.sign_own, "dw-own-layer"),
    Avoided(R.drawable.ic_map_avoid, R.string.sign_avoided, "dw-avoided"),
    Fuel(R.drawable.ic_map_fuel, R.string.nearby_fuel, NEARBY_LAYER, "dw-nearby-FUEL"),
    Charging(R.drawable.ic_map_charging, R.string.nearby_charging, NEARBY_LAYER, "dw-nearby-CHARGING"),
    Parking(R.drawable.ic_map_parking, R.string.nearby_parking, NEARBY_LAYER, "dw-nearby-PARKING"),
    Food(R.drawable.ic_map_food, R.string.nearby_food, NEARBY_LAYER, "dw-nearby-FOOD"),
}

/** The sign of a tapped feature: by the [image] it carries where one layer has several. */
internal fun signOf(
    layer: String,
    image: String?,
): MapSign? = MapSign.entries.firstOrNull { it.layer == layer && (it.image == null || it.image == image) }

private class Named(
    val sign: MapSign,
    val at: GeoPoint,
    /** Of a place of the list, where in it. */
    val place: Int?,
)

/** A tap on a sign of the map writes its name over it for a moment. */
@Composable
internal fun SignNames(
    map: MapLibreMap?,
    style: Style?,
) {
    var named by remember(style) { mutableStateOf<Named?>(null) }
    val reach = with(LocalDensity.current) { REACH.toPx() }
    val nearby by rememberUpdatedState(LocalNearby.current)
    val pick by rememberUpdatedState(LocalNearbyPick.current)
    DisposableEffect(map, style) {
        val tap =
            MapLibreMap.OnMapClickListener { at ->
                val spot = map?.projection?.toScreenLocation(at)
                val found = spot?.let { map.signNear(it, reach) }
                // A place of the list opens as from its row. Any other sign only says what it is.
                val place = found?.takeIf { it.sign.layer == NEARBY_LAYER }?.let { nearby.places.signedAt(it.at.point(), it.place) }
                named = found.takeIf { place == null }
                place?.let(pick)
                found != null
            }
        map?.addOnMapClickListener(tap)
        onDispose { map?.removeOnMapClickListener(tap) }
    }
    val resources = LocalResources.current
    val density = LocalDensity.current
    LaunchedEffect(style, named) {
        val loaded = style ?: return@LaunchedEffect
        val shown = named
        if (shown == null) {
            loaded.getLayer(NAME)?.setProperties(PropertyFactory.visibility(Property.NONE))
            return@LaunchedEffect
        }
        if (loaded.getSource(NAME) == null) {
            loaded.addSource(GeoJsonSource(NAME))
            loaded.addLayer(
                SymbolLayer(NAME, NAME).withProperties(
                    PropertyFactory.iconImage(NAME),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    PropertyFactory.iconOffset(arrayOf(0f, -ABOVE)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        loaded.addImage(NAME, with(density) { nameBadge(resources.getString(shown.sign.title), NAME_SIZE.toPx(), NAME_ROOM.toPx()) })
        loaded.getSourceAs<GeoJsonSource>(NAME)?.setGeoJson(Feature.fromGeometry(shown.at))
        loaded.getLayer(NAME)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
        delay(NAMED_MS)
        named = null
    }
}

private fun GeoPoint.point() = Point(latitude(), longitude())

/** The sign nearest the finger, of those within its [reach]: signs often stand side by side. */
private fun MapLibreMap.signNear(
    spot: PointF,
    reach: Float,
): Named? {
    val box = RectF(spot.x - reach, spot.y - reach, spot.x + reach, spot.y + reach)
    return MapSign.entries
        .map(MapSign::layer)
        .distinct()
        .flatMap { layer -> queryRenderedFeatures(box, layer).mapNotNull { named(layer, it) } }
        .minByOrNull {
            val drawn = projection.toScreenLocation(LatLng(it.at.latitude(), it.at.longitude()))
            hypot(drawn.x - spot.x, drawn.y - spot.y)
        }
}

private fun named(
    layer: String,
    feature: Feature,
): Named? {
    val at = feature.geometry() as? GeoPoint ?: return null
    val image = if (feature.hasProperty(ICON)) feature.getStringProperty(ICON) else null
    val place = if (feature.hasProperty(NEARBY_PLACE)) feature.getNumberProperty(NEARBY_PLACE).toInt() else null
    return signOf(layer, image)?.let { Named(it, at, place) }
}

/** A dark pill with the name in it, drawn here so it needs no font from the map. */
private fun nameBadge(
    text: String,
    sizePx: Float,
    roomPx: Float,
): Bitmap {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textSize = sizePx
    val height = paint.descent() - paint.ascent() + roomPx
    val width = paint.measureText(text) + 2 * roomPx
    val bitmap = createBitmap(width.toInt().coerceAtLeast(1), height.toInt().coerceAtLeast(1))
    val canvas = Canvas(bitmap)
    paint.color = Navy.toArgb()
    canvas.drawRoundRect(0f, 0f, width, height, height / 2, height / 2, paint)
    paint.color = Color.White.toArgb()
    canvas.drawText(text, roomPx, roomPx / 2 - paint.ascent(), paint)
    return bitmap
}

/** A sign drawn as the map draws it: the signs keep their own colors. */
@Composable
internal fun SignPicture(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val picture = remember(icon) { ContextCompat.getDrawable(context, icon)?.let { BitmapPainter(it.toBitmap().asImageBitmap()) } }
    picture?.let { Image(it, contentDescription = null, modifier = modifier) }
}

/** Every sign beside its name, for the guide. */
@Composable
internal fun SignLegend() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (sign in MapSign.entries) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SignPicture(sign.icon, Modifier.size(32.dp))
                Text(stringResource(sign.title), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

private const val NAME = "dw-sign-name"
private const val ICON = "icon"

/** Clear of the sign itself, in the map's own points. */
private const val ABOVE = 18f
private const val NAMED_MS = 4_000L
private val REACH = 24.dp
private val NAME_SIZE = 16.sp
private val NAME_ROOM = 12.dp
