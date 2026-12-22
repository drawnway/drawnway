package app.drawnway.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.core.graphics.createBitmap
import app.drawnway.core.Point
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point as GeoPoint

private const val SOURCE = "dw-stops"
private const val NUMBER = "number"
private const val SIZE_DP = 28f
private const val RIM_DP = 3f
private const val DIGIT_PART = 0.6f

/** As many as the core takes for stops in a file. */
private const val MAX_NUMBERED = 20
private const val TWO_DIGITS = 10
private const val SMALLER = 0.8f

/** The stops of the road route, in order. Handed to the map this way, past a function that can take no more. */
internal val LocalStops = compositionLocalOf<List<Point>> { emptyList() }

/** Each stop with its place in the order, so the map says which comes first. */
@Composable
internal fun StopNumbersLayer(
    style: Style?,
    stops: List<Point>,
) {
    val sizePx = with(LocalDensity.current) { SIZE_DP * density }
    val rimPx = with(LocalDensity.current) { RIM_DP * density }
    LaunchedEffect(style, stops) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(SOURCE) == null) {
            for (number in 1..MAX_NUMBERED) loaded.addImage(image(number), numberBadge(number, sizePx, rimPx))
            loaded.addSource(GeoJsonSource(SOURCE))
            loaded.addLayer(
                SymbolLayer("dw-stops-layer", SOURCE).withProperties(
                    PropertyFactory.iconImage(Expression.get(NUMBER)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        val features =
            stops.take(MAX_NUMBERED).mapIndexed { index, stop ->
                Feature.fromGeometry(GeoPoint.fromLngLat(stop.lng, stop.lat)).apply { addStringProperty(NUMBER, image(index + 1)) }
            }
        loaded.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

private fun image(number: Int): String = "$SOURCE-$number"

/** A dark disc with a light rim and the number in it, drawn here so it needs no font from the map. */
private fun numberBadge(
    number: Int,
    sizePx: Float,
    rimPx: Float,
): Bitmap {
    val side = sizePx.toInt().coerceAtLeast(1)
    val bitmap = createBitmap(side, side)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val middle = side / 2f
    paint.color = Color.White.toArgb()
    canvas.drawCircle(middle, middle, middle, paint)
    paint.color = Navy.toArgb()
    canvas.drawCircle(middle, middle, middle - rimPx, paint)
    paint.color = Color.White.toArgb()
    paint.textAlign = Paint.Align.CENTER
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textSize = side * DIGIT_PART * (if (number >= TWO_DIGITS) SMALLER else 1f)
    canvas.drawText(number.toString(), middle, middle - (paint.ascent() + paint.descent()) / 2f, paint)
    return bitmap
}
