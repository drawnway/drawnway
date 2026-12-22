package app.drawnway.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.graphics.createBitmap
import app.drawnway.VehicleLook
import app.drawnway.VehicleShape
import kotlin.math.hypot
import kotlin.math.min

internal const val UNIT = 100f
internal const val CENTER = UNIT / 2
internal const val TYRE = 0xFF10161F.toInt()
internal const val TAIL_LIGHT = 0xFFFF4D57.toInt()
private const val OUTLINE_SHADE = 0.4f
private const val OUTLINE_WIDTH = 1.8f

/** What one vehicle picture depends on: the cache of drawn pictures is keyed by it. */
internal data class VehicleKey(
    val look: VehicleLook,
    val sizePx: Int,
)

/**
 * The picture of a vehicle, or null for the few milliseconds it takes to draw it off the main
 * thread. A picture drawn before comes back at once.
 */
@Composable
internal fun rememberVehicleBitmap(
    look: VehicleLook,
    sizePx: Int,
): ImageBitmap? {
    val cache = LocalVehicleBitmaps.current
    val key = VehicleKey(look, sizePx)
    cache.peek(key)?.let { return it }
    return produceState<ImageBitmap?>(initialValue = null, key, cache) { value = cache.get(key) }.value
}

/**
 * Draws the vehicle as the driving camera sees it: from behind and above, heading up the
 * screen. Drawn in code so one shape takes any color and decoration and stays sharp at any size.
 */
fun renderVehicle(
    look: VehicleLook,
    sizePx: Int,
): Bitmap {
    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)
    canvas.scale(sizePx / UNIT, sizePx / UNIT)
    val pens = Pens()
    val color = look.color.argb
    // Where a decoration sits: the roof of a car, the helmet of a rider, the middle of the arrow.
    val top =
        when (look.shape) {
            VehicleShape.Arrow -> pens.drawArrow(canvas, color)
            VehicleShape.Motorcycle -> pens.drawRider(canvas, color, MOTORCYCLE)
            VehicleShape.Scooter -> pens.drawRider(canvas, color, SCOOTER)
            VehicleShape.Bicycle -> pens.drawRider(canvas, color, BICYCLE)
            VehicleShape.Hatch -> CarPainter(canvas, pens, color, HATCH).draw(look.theme)
            VehicleShape.Car -> CarPainter(canvas, pens, color, SEDAN).draw(look.theme)
            VehicleShape.Suv -> CarPainter(canvas, pens, color, SUV).draw(look.theme)
            VehicleShape.OffRoad -> CarPainter(canvas, pens, color, OFF_ROAD).draw(look.theme)
            VehicleShape.Sports -> CarPainter(canvas, pens, color, SPORTS).draw(look.theme)
            VehicleShape.Pickup -> CarPainter(canvas, pens, color, PICKUP).draw(look.theme)
            VehicleShape.Van -> CarPainter(canvas, pens, color, VAN).draw(look.theme)
        }
    pens.drawOrnament(canvas, look.theme, top)
    return bitmap
}

/**
 * The paints one picture needs, reused for every shape in it. A paint is only valid until the
 * next call that asks for the same kind, which is how every draw call here uses it.
 */
internal class Pens {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun fill(color: Int): Paint = fillPaint.also { it.color = color }

    fun stroke(
        color: Int,
        width: Float,
    ): Paint =
        strokePaint.also {
            it.color = color
            it.strokeWidth = width
        }

    /** The line around a body: a darker tone of its own color, softer than one black for all. */
    fun outline(color: Int): Paint = stroke(shade(color, OUTLINE_SHADE), OUTLINE_WIDTH)

    /** Darker at the sides, lighter down the middle: reads as a rounded body. */
    fun body(
        color: Int,
        left: Float,
        right: Float,
    ): Paint =
        bodyPaint.also {
            it.shader =
                LinearGradient(
                    left,
                    0f,
                    right,
                    0f,
                    intArrayOf(shade(color, 0.7f), color, shade(color, 1.14f), color, shade(color, 0.7f)),
                    floatArrayOf(0f, 0.2f, 0.5f, 0.8f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }

    /** One color at [top] turning into another at [bottom]: glass, and light falling on paint. */
    fun fade(
        top: Float,
        bottom: Float,
        from: Int,
        to: Int,
    ): Paint = fadePaint.also { it.shader = LinearGradient(0f, top, 0f, bottom, from, to, Shader.TileMode.CLAMP) }
}

internal fun shade(
    color: Int,
    factor: Float,
): Int {
    val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
    val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
    val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
    return Color.rgb(r, g, b)
}

/**
 * A closed shape through the given corners, each one rounded by [radius]. The corners come as
 * x and y in turn. Every body here is made of it, which is what keeps them from looking boxy.
 */
internal fun rounded(
    radius: Float,
    vararg corners: Float,
): Path {
    val count = corners.size / 2
    val path = Path()
    for (index in 0 until count) {
        val x = corners[2 * index]
        val y = corners[2 * index + 1]
        val before = (index + count - 1) % count
        val after = (index + 1) % count
        val (inX, inY) = toward(x, y, corners[2 * before], corners[2 * before + 1], radius)
        val (outX, outY) = toward(x, y, corners[2 * after], corners[2 * after + 1], radius)
        if (index == 0) path.moveTo(inX, inY) else path.lineTo(inX, inY)
        path.quadTo(x, y, outX, outY)
    }
    path.close()
    return path
}

/** The point [radius] away from a corner on the way to its neighbor, at most half way there. */
private fun toward(
    x: Float,
    y: Float,
    toX: Float,
    toY: Float,
    radius: Float,
): Pair<Float, Float> {
    val length = hypot(toX - x, toY - y)
    if (length == 0f) return x to y
    val step = min(radius, length / 2) / length
    return (x + (toX - x) * step) to (y + (toY - y) * step)
}

/** The shadow a vehicle throws on the road: darker close under it, fading outward. */
internal fun Pens.drawShadow(
    canvas: Canvas,
    area: RectF,
) {
    canvas.drawOval(RectF(area.left - 3f, area.top - 2f, area.right + 3f, area.bottom + 3f), fill(0x1F000000))
    canvas.drawOval(area, fill(0x3D000000))
}

private fun Pens.drawArrow(
    canvas: Canvas,
    color: Int,
): Float {
    fun arrow(dy: Float) = rounded(5f, 50f, 9f + dy, 83f, 82f + dy, 50f, 67f + dy, 17f, 82f + dy)
    drawShadow(canvas, RectF(24f, 78f, 76f, 95f))
    // A darker copy below gives the arrow thickness.
    canvas.drawPath(arrow(6f), fill(shade(color, 0.5f)))
    canvas.drawPath(arrow(6f), outline(color))
    canvas.drawPath(arrow(0f), body(color, 17f, 83f))
    canvas.drawPath(arrow(0f), fade(9f, 60f, 0x59FFFFFF, 0x00FFFFFF))
    canvas.drawPath(arrow(0f), stroke(Color.WHITE, 2.6f))
    return 48f
}
