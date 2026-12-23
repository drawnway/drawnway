package app.drawnway.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import org.maplibre.android.maps.ImageContent
import org.maplibre.android.maps.ImageStretches
import org.maplibre.android.maps.Style
import kotlin.math.roundToInt

/** The name the map styles ask for behind the number of a main road. */
internal const val ROAD_NUMBER_IMAGE = "dw-road-number"

private const val SIDE_DP = 20
private const val CORNER_DP = 4f
private const val RIM_DP = 1f
private val PLATE = Color(0xFF3D5A80)
private val PLATE_RIM = Color(0xFFFFFFFF)

/** The plate behind the number of a main road. Its middle stretches, so one picture fits any number. */
internal fun addRoadNumberImage(
    style: Style,
    density: Float,
) {
    val side = (SIDE_DP * density).roundToInt().coerceAtLeast(1)
    val corner = CORNER_DP * density
    val middle = listOf(ImageStretches(corner, side - corner))
    val content = ImageContent(0f, 0f, side.toFloat(), side.toFloat())
    style.addImage(ROAD_NUMBER_IMAGE, plate(side, corner, RIM_DP * density), middle, middle, content)
}

private fun plate(
    side: Int,
    corner: Float,
    rim: Float,
): Bitmap {
    val bitmap = createBitmap(side, side)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val edge = side.toFloat()
    paint.color = PLATE_RIM.toArgb()
    canvas.drawRoundRect(0f, 0f, edge, edge, corner, corner, paint)
    paint.color = PLATE.toArgb()
    canvas.drawRoundRect(rim, rim, edge - rim, edge - rim, corner - rim, corner - rim, paint)
    return bitmap
}
