package app.drawnway.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import org.maplibre.android.maps.Style
import kotlin.math.roundToInt

/** The name the map styles give the arrow of a one-way street. */
internal const val ONE_WAY_IMAGE = "dw-one-way"

private const val WIDTH_DP = 22f
private const val HEIGHT_DP = 14f
private const val STROKE_DP = 2.4f
private const val RIM_DP = 5f
private const val HEAD_DP = 4f
private val ARROW = Color(0xFFFFFFFF)
private val ARROW_RIM = Color(0xFF3B4A5C)

/**
 * The arrow along a one-way street. White with a dark rim, it reads on a light road, on a dark
 * one and on the route, and a picture of ours needs no letters from the network.
 */
internal fun addOneWayImage(
    style: Style,
    density: Float,
) {
    val bitmap: Bitmap = createBitmap((WIDTH_DP * density).roundToInt(), (HEIGHT_DP * density).roundToInt())
    val middle = HEIGHT_DP / 2
    val tip = WIDTH_DP - RIM_DP
    val arrow =
        Path().apply {
            moveTo(RIM_DP, middle)
            lineTo(tip, middle)
            moveTo(tip - HEAD_DP, middle - HEAD_DP)
            lineTo(tip, middle)
            lineTo(tip - HEAD_DP, middle + HEAD_DP)
        }
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    Canvas(bitmap).run {
        scale(density, density)
        for ((color, width) in listOf(ARROW_RIM to RIM_DP, ARROW to STROKE_DP)) {
            paint.color = color.toArgb()
            paint.strokeWidth = width
            drawPath(arrow, paint)
        }
    }
    style.addImage(ONE_WAY_IMAGE, bitmap)
}
