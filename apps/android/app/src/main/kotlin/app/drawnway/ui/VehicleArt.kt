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
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape

private const val UNIT = 100f
private val OUTLINE = Navy.toArgb()
private const val GLASS = 0xFF1B2A3D.toInt()
private const val GLASS_SHINE = 0xFF3D5673.toInt()
private const val TYRE = 0xFF10161F.toInt()

/** What one vehicle picture depends on: the cache of drawn pictures is keyed by it. */
internal data class VehicleKey(
    val shape: VehicleShape,
    val color: VehicleColor,
    val sizePx: Int,
)

/**
 * The picture of a vehicle, or null for the few milliseconds it takes to draw it off the main
 * thread. A picture drawn before comes back at once.
 */
@Composable
internal fun rememberVehicleBitmap(
    shape: VehicleShape,
    color: VehicleColor,
    sizePx: Int,
): ImageBitmap? {
    val cache = LocalVehicleBitmaps.current
    val key = VehicleKey(shape, color, sizePx)
    cache.peek(key)?.let { return it }
    return produceState<ImageBitmap?>(initialValue = null, key, cache) { value = cache.get(key) }.value
}

/**
 * Draws the vehicle as the driving camera sees it: from behind and above, heading up the
 * screen. Drawn in code so one shape takes any color and stays sharp at any size.
 */
fun renderVehicle(
    shape: VehicleShape,
    color: VehicleColor,
    sizePx: Int,
): Bitmap {
    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)
    canvas.scale(sizePx / UNIT, sizePx / UNIT)
    val pens = Pens()
    when (shape) {
        VehicleShape.Arrow -> pens.drawArrow(canvas, color.argb)
        VehicleShape.Car -> pens.drawCar(canvas, color.argb, CAR)
        VehicleShape.Suv -> pens.drawCar(canvas, color.argb, SUV)
        VehicleShape.Motorcycle -> pens.drawMotorcycle(canvas, color.argb)
    }
    return bitmap
}

/**
 * The outline of a car in that view. The far end (the bonnet) is narrower than the near end
 * (the tail), which is what gives the depth. All values are in a 100 by 100 box.
 */
private class CarShape(
    val frontHalf: Float,
    val rearHalf: Float,
    val top: Float,
    val screenTop: Float,
    val roofTop: Float,
    val roofBottom: Float,
    val glassBottom: Float,
    val deck: Float,
    val bottom: Float,
    val cabinInset: Float,
    val rails: Boolean,
)

private val CAR =
    CarShape(
        frontHalf = 19f,
        rearHalf = 27f,
        top = 22f,
        screenTop = 37f,
        roofTop = 44f,
        roofBottom = 59f,
        glassBottom = 69f,
        deck = 75f,
        bottom = 91f,
        cabinInset = 5.5f,
        rails = false,
    )

private val SUV =
    CarShape(
        frontHalf = 21f,
        rearHalf = 29f,
        top = 17f,
        screenTop = 31f,
        roofTop = 37f,
        roofBottom = 63f,
        glassBottom = 71f,
        deck = 74f,
        bottom = 93f,
        cabinInset = 4f,
        rails = true,
    )

/**
 * The three paints one picture needs, reused for every shape in it. A paint is only valid
 * until the next call that asks for the same kind, which is how every draw call here uses it.
 */
private class Pens {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun fill(color: Int): Paint = fillPaint.also { it.color = color }

    fun stroke(
        color: Int,
        width: Float,
    ): Paint =
        strokePaint.also {
            it.color = color
            it.strokeWidth = width
        }

    /** Darker at the sides, lighter down the middle: reads as a rounded body. */
    fun body(
        color: Int,
        left: Float,
        right: Float,
    ): Paint =
        bodyPaint.also {
            it.color = color
            it.shader =
                LinearGradient(
                    left,
                    0f,
                    right,
                    0f,
                    intArrayOf(shade(color, 0.72f), color, shade(color, 1.12f), color, shade(color, 0.72f)),
                    floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }
}

private fun shade(
    color: Int,
    factor: Float,
): Int {
    val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
    val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
    val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
    return Color.rgb(r, g, b)
}

private fun quad(
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    x3: Float,
    y3: Float,
    x4: Float,
    y4: Float,
) = Path().apply {
    moveTo(x1, y1)
    lineTo(x2, y2)
    lineTo(x3, y3)
    lineTo(x4, y4)
    close()
}

private fun Pens.drawCar(
    canvas: Canvas,
    color: Int,
    car: CarShape,
) {
    val center = UNIT / 2

    // Half the body width at a height: the body widens as it comes toward the viewer.
    fun half(y: Float) = car.frontHalf + (car.rearHalf - car.frontHalf) * ((y - car.top) / (car.deck - car.top))

    fun band(
        y1: Float,
        y2: Float,
        inset1: Float,
        inset2: Float,
    ) = quad(
        center - half(y1) + inset1,
        y1,
        center + half(y1) - inset1,
        y1,
        center + half(y2) - inset2,
        y2,
        center - half(y2) + inset2,
        y2,
    )

    // Shadow on the road.
    canvas.drawOval(RectF(center - car.rearHalf - 3f, car.deck - 4f, center + car.rearHalf + 3f, car.bottom + 5f), fill(0x55000000))

    // Rear wheels, mostly hidden by the tail.
    fun wheel(x: Float) = canvas.drawRoundRect(RectF(x, car.deck + 4f, x + 7f, car.bottom + 2.5f), 3f, 3f, fill(TYRE))
    wheel(center - car.rearHalf - 1.5f)
    wheel(center + car.rearHalf - 5.5f)

    // Mirrors.
    val mirrorY = car.screenTop + 2f

    fun mirrorAt(side: Float) {
        val edge = center + side * half(mirrorY)
        val mirror = RectF(minOf(edge, edge + side * 5.5f), mirrorY, maxOf(edge, edge + side * 5.5f), mirrorY + 4.5f)
        canvas.drawRoundRect(mirror, 2f, 2f, fill(shade(color, 0.75f)))
        canvas.drawRoundRect(mirror, 2f, 2f, stroke(OUTLINE, 1.4f))
    }
    mirrorAt(-1f)
    mirrorAt(1f)

    // The top of the body, from the bonnet to the boot lid.
    val top =
        Path().apply {
            moveTo(center - car.frontHalf + 5f, car.top)
            lineTo(center + car.frontHalf - 5f, car.top)
            quadTo(center + car.frontHalf, car.top, center + car.frontHalf + 0.6f, car.top + 5f)
            lineTo(center + car.rearHalf, car.deck)
            lineTo(center - car.rearHalf, car.deck)
            lineTo(center - car.frontHalf - 0.6f, car.top + 5f)
            quadTo(center - car.frontHalf, car.top, center - car.frontHalf + 5f, car.top)
            close()
        }
    canvas.drawPath(top, body(color, center - car.rearHalf, center + car.rearHalf))

    // The tail faces the viewer, so it is in shade.
    val tail = RectF(center - car.rearHalf, car.deck - 1f, center + car.rearHalf, car.bottom)
    canvas.drawRoundRect(tail, 5f, 5f, body(shade(color, 0.78f), tail.left, tail.right))
    canvas.drawRect(RectF(tail.left, car.deck - 1f, tail.right, car.deck + 4f), body(shade(color, 0.78f), tail.left, tail.right))
    canvas.drawRoundRect(RectF(tail.left + 1.5f, car.bottom - 4.5f, tail.right - 1.5f, car.bottom - 0.8f), 2f, 2f, fill(shade(color, 0.5f)))
    // Lights and the plate.
    val lightWidth = car.rearHalf * 0.5f

    fun tailLight(x: Float) {
        canvas.drawRoundRect(RectF(x, car.deck + 2.5f, x + lightWidth, car.deck + 7.5f), 2f, 2f, fill(0xFFE5484D.toInt()))
        canvas.drawRoundRect(RectF(x + 1.5f, car.deck + 3.5f, x + lightWidth * 0.55f, car.deck + 5f), 1f, 1f, fill(0xFFFF9A9D.toInt()))
    }
    tailLight(tail.left + 2f)
    tailLight(tail.right - 2f - lightWidth)
    canvas.drawRoundRect(RectF(center - 6.5f, car.deck + 4f, center + 6.5f, car.deck + 9f), 1.2f, 1.2f, fill(0xFFE8EEF5.toInt()))

    // Cabin: windscreen, roof and rear window, set in from the body sides.
    canvas.drawPath(band(car.screenTop, car.roofTop, car.cabinInset - 1.5f, car.cabinInset + 1.5f), fill(GLASS))
    canvas.drawPath(band(car.roofBottom, car.glassBottom, car.cabinInset + 1.5f, car.cabinInset - 1f), fill(GLASS))
    // Side windows show as thin dark edges along the roof.
    canvas.drawPath(band(car.roofTop, car.roofBottom, car.cabinInset - 0.5f, car.cabinInset - 0.5f), fill(GLASS))
    val roofLeft = center - half(car.roofTop) + car.cabinInset + 2.5f
    val roofRight = center + half(car.roofTop) - car.cabinInset - 2.5f
    val roof =
        quad(
            roofLeft,
            car.roofTop - 0.5f,
            roofRight,
            car.roofTop - 0.5f,
            center + half(car.roofBottom) - car.cabinInset - 2.5f,
            car.roofBottom + 0.5f,
            center - half(car.roofBottom) + car.cabinInset + 2.5f,
            car.roofBottom + 0.5f,
        )
    canvas.drawPath(roof, body(shade(color, 1.08f), roofLeft, roofRight))
    if (car.rails) {
        val railColor = shade(color, 0.5f)
        canvas.drawLine(roofLeft + 2.5f, car.roofTop + 3f, roofLeft + 1.2f, car.roofBottom - 3f, stroke(railColor, 1.6f))
        canvas.drawLine(roofRight - 2.5f, car.roofTop + 3f, roofRight - 1.2f, car.roofBottom - 3f, stroke(railColor, 1.6f))
    }
    // Light across the rear window.
    val shineY = car.roofBottom + 3.5f
    canvas.drawLine(center - half(shineY) + car.cabinInset + 5f, shineY, center + 2f, shineY, stroke(GLASS_SHINE, 2f))

    // Outline of the whole car.
    canvas.drawPath(top, stroke(OUTLINE, 2.2f))
    canvas.drawRoundRect(tail, 5f, 5f, stroke(OUTLINE, 2.2f))
    canvas.drawLine(tail.left + 3f, car.deck, tail.right - 3f, car.deck, stroke(shade(color, 0.6f), 1.2f))
}

private fun Pens.drawMotorcycle(
    canvas: Canvas,
    color: Int,
) {
    val center = UNIT / 2
    canvas.drawOval(RectF(32f, 78f, 68f, 98f), fill(0x55000000))
    // Front of the bike, beyond the rider: handlebar and mirrors.
    canvas.drawLine(29f, 37f, 71f, 37f, stroke(OUTLINE, 5f))
    canvas.drawLine(29f, 37f, 71f, 37f, stroke(0xFFB8C4D2.toInt(), 2.2f))

    fun mirrorAt(x: Float) {
        canvas.drawCircle(x, 31f, 3.6f, fill(shade(color, 0.8f)))
        canvas.drawCircle(x, 31f, 3.6f, stroke(OUTLINE, 1.4f))
    }
    mirrorAt(27f)
    mirrorAt(73f)
    // Rear wheel and tail.
    canvas.drawRoundRect(RectF(44f, 66f, 56f, 96f), 6f, 6f, fill(TYRE))
    val seat = RectF(39f, 54f, 61f, 78f)
    canvas.drawRoundRect(seat, 9f, 10f, body(color, seat.left, seat.right))
    canvas.drawRoundRect(seat, 9f, 10f, stroke(OUTLINE, 2.2f))
    canvas.drawRoundRect(RectF(45f, 73f, 55f, 77f), 1.5f, 1.5f, fill(0xFFE5484D.toInt()))
    // Rider: jacket and helmet.
    val jacket = RectF(34f, 30f, 66f, 64f)
    canvas.drawRoundRect(jacket, 14f, 14f, body(0xFF2B3542.toInt(), jacket.left, jacket.right))
    canvas.drawRoundRect(jacket, 14f, 14f, stroke(OUTLINE, 2.2f))
    canvas.drawCircle(center, 22f, 11f, body(color, 39f, 61f))
    canvas.drawCircle(center, 22f, 11f, stroke(OUTLINE, 2.2f))
    canvas.drawArc(RectF(42f, 14f, 58f, 30f), 205f, 90f, false, stroke(Color.WHITE, 2f))
}

private fun Pens.drawArrow(
    canvas: Canvas,
    color: Int,
) {
    fun arrow(dy: Float) =
        Path().apply {
            moveTo(50f, 10f + dy)
            lineTo(82f, 82f + dy)
            lineTo(50f, 67f + dy)
            lineTo(18f, 82f + dy)
            close()
        }
    canvas.drawOval(RectF(24f, 76f, 76f, 96f), fill(0x44000000))
    // A darker copy below gives the arrow thickness.
    canvas.drawPath(arrow(7f), fill(shade(color, 0.55f)))
    canvas.drawPath(arrow(7f), stroke(OUTLINE, 2.4f))
    canvas.drawPath(arrow(0f), body(color, 18f, 82f))
    canvas.drawPath(arrow(0f), stroke(OUTLINE, 2.4f))
    canvas.drawLine(50f, 16f, 50f, 62f, stroke(shade(color, 1.2f), 1.6f))
}
