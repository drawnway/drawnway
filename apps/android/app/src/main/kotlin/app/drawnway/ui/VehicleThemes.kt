package app.drawnway.ui

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withRotation
import androidx.core.graphics.withScale
import androidx.core.graphics.withTranslation
import app.drawnway.VehicleTheme

private const val GOLD = 0xFFFFC53D.toInt()
private const val RED = 0xFFD92B3A.toInt()
private const val INK = 0xFF1B2330.toInt()
private const val SNOW = 0xFFF7FAFC.toInt()
private const val BULB = 1.5f
private const val ORNAMENT_SCALE = 1.25f

/** The colors of the string of lights a decoration hangs across a car, in turn. */
private fun lightsOf(theme: VehicleTheme): IntArray? =
    when (theme) {
        VehicleTheme.None -> null
        VehicleTheme.Holidays -> intArrayOf(RED, 0xFF2FB56A.toInt(), GOLD, 0xFF3D8BFF.toInt())
        VehicleTheme.LunarNewYear -> intArrayOf(RED, GOLD)
        VehicleTheme.Carnival -> intArrayOf(0xFFE84FB6.toInt(), GOLD, 0xFF2FB56A.toInt(), 0xFF3D8BFF.toInt(), 0xFF9B5DE5.toInt())
        VehicleTheme.Diwali -> intArrayOf(0xFFFF9F1C.toInt(), GOLD)
        VehicleTheme.Halloween -> intArrayOf(0xFFFF7A1A.toInt(), 0xFF9B5DE5.toInt())
    }

/** A string of small lights from [left] to [right], hanging a little in the middle. */
internal fun Pens.drawGarland(
    canvas: Canvas,
    theme: VehicleTheme,
    left: Float,
    right: Float,
    y: Float,
) {
    val colors = lightsOf(theme) ?: return
    val sag = 2.2f
    val wire =
        Path().apply {
            moveTo(left, y)
            quadTo((left + right) / 2, y + 2 * sag, right, y)
        }
    canvas.drawPath(wire, stroke(INK, 0.6f))
    val count = ((right - left) / 6f).toInt().coerceAtLeast(2)
    for (index in 0..count) {
        val along = index / count.toFloat()
        // The height of the wire at that point, from the same curve.
        val drop = 4 * sag * along * (1 - along)
        val x = left + (right - left) * along
        canvas.drawCircle(x, y + drop + 0.6f, BULB, fill(colors[index % colors.size]))
        canvas.drawCircle(x - 0.4f, y + drop + 0.2f, 0.5f, fill(0xB3FFFFFF.toInt()))
    }
}

/** Draws what the decoration puts on top of the vehicle, around the point 50, [y]. */
internal fun Pens.drawOrnament(
    canvas: Canvas,
    theme: VehicleTheme,
    y: Float,
) {
    if (theme == VehicleTheme.None) return
    canvas.withTranslation(CENTER, y) {
        scale(ORNAMENT_SCALE, ORNAMENT_SCALE)
        drawOval(RectF(-8.5f, 3.5f, 8.5f, 8.5f), fill(0x40000000))
        when (theme) {
            VehicleTheme.None -> Unit
            VehicleTheme.Holidays -> hat(this)
            VehicleTheme.LunarNewYear -> lantern(this)
            VehicleTheme.Carnival -> mask(this)
            VehicleTheme.Diwali -> lamp(this)
            VehicleTheme.Halloween -> pumpkin(this)
        }
    }
}

private fun Pens.hat(canvas: Canvas) {
    val cone =
        Path().apply {
            moveTo(-7.5f, 4f)
            quadTo(-5f, -9f, 5f, -10.5f)
            quadTo(3.5f, -2f, 7.5f, 4f)
            close()
        }
    canvas.drawPath(cone, fill(RED))
    canvas.drawPath(cone, stroke(shade(RED, 0.55f), 0.9f))
    val brim = RectF(-9f, 2.6f, 9f, 6.8f)
    canvas.drawRoundRect(brim, 2.1f, 2.1f, fill(SNOW))
    canvas.drawRoundRect(brim, 2.1f, 2.1f, stroke(0xFFB9C4D0.toInt(), 0.7f))
    canvas.drawCircle(6f, -10.5f, 2.8f, fill(SNOW))
    canvas.drawCircle(6f, -10.5f, 2.8f, stroke(0xFFB9C4D0.toInt(), 0.7f))
}

private fun Pens.lantern(canvas: Canvas) {
    canvas.drawLine(0f, 6f, 0f, 10.5f, stroke(GOLD, 1.3f))
    val glow = RectF(-7f, -8f, 7f, 6.5f)
    canvas.drawOval(glow, fill(RED))
    canvas.drawOval(RectF(-3.4f, -8f, 3.4f, 6.5f), stroke(shade(RED, 0.62f), 0.8f))
    canvas.drawOval(glow, stroke(shade(RED, 0.55f), 0.9f))
    canvas.drawOval(RectF(-4.6f, -5.5f, -1.4f, 0.5f), fill(0x59FFFFFF))
    canvas.drawRoundRect(RectF(-3.8f, -10f, 3.8f, -7.2f), 1f, 1f, fill(GOLD))
    canvas.drawRoundRect(RectF(-3.8f, 5.2f, 3.8f, 7.6f), 1f, 1f, fill(GOLD))
}

private fun Pens.mask(canvas: Canvas) {
    val feathers = intArrayOf(0xFF2FB56A.toInt(), GOLD, 0xFFE84FB6.toInt())
    for ((index, color) in feathers.withIndex()) {
        canvas.withRotation((index - 1) * 28f, 0f, 2f) {
            drawOval(RectF(-2.4f, -12f, 2.4f, 0f), fill(color))
            drawLine(0f, -10.5f, 0f, -1f, stroke(shade(color, 0.6f), 0.6f))
        }
    }
    val purple = 0xFF7B3FE4.toInt()
    val face = rounded(3.2f, -9.5f, -2.5f, 9.5f, -2.5f, 8f, 4.6f, 0f, 2.6f, -8f, 4.6f)
    canvas.drawPath(face, fill(purple))
    canvas.drawPath(face, stroke(GOLD, 0.9f))
    canvas.drawOval(RectF(-6.4f, -0.9f, -2f, 2.3f), fill(INK))
    canvas.drawOval(RectF(2f, -0.9f, 6.4f, 2.3f), fill(INK))
}

private fun Pens.lamp(canvas: Canvas) {
    val flame =
        Path().apply {
            moveTo(0f, -11f)
            quadTo(5f, -3.5f, 0f, 0.5f)
            quadTo(-5f, -3.5f, 0f, -11f)
            close()
        }
    canvas.drawCircle(0f, -4f, 7.5f, fill(0x40FFC53D))
    canvas.drawPath(flame, fill(0xFFFF8A1F.toInt()))
    canvas.withScale(0.52f, 0.6f, 0f, 0f) { drawPath(flame, fill(0xFFFFE27A.toInt())) }
    val clay = 0xFFB4531F.toInt()
    val bowl =
        Path().apply {
            moveTo(-8.5f, 0.5f)
            quadTo(0f, 12f, 8.5f, 0.5f)
            close()
        }
    canvas.drawPath(bowl, fill(clay))
    canvas.drawPath(bowl, stroke(shade(clay, 0.6f), 0.8f))
    canvas.drawLine(-8.5f, 0.5f, 8.5f, 0.5f, stroke(GOLD, 1.3f))
}

private fun Pens.pumpkin(canvas: Canvas) {
    val orange = 0xFFFF7A1A.toInt()
    canvas.drawRoundRect(RectF(-1.3f, -9.5f, 1.5f, -5f), 0.8f, 0.8f, fill(0xFF3F8F4B.toInt()))
    val gourd = RectF(-9f, -6.5f, 9f, 7f)
    canvas.drawOval(gourd, fill(orange))
    canvas.drawOval(RectF(-4.2f, -6.5f, 4.2f, 7f), stroke(shade(orange, 0.72f), 0.8f))
    canvas.drawOval(gourd, stroke(shade(orange, 0.55f), 0.9f))
    canvas.drawPath(rounded(0.4f, -5.2f, -0.6f, -1.6f, -0.6f, -3.4f, -3.6f), fill(INK))
    canvas.drawPath(rounded(0.4f, 1.6f, -0.6f, 5.2f, -0.6f, 3.4f, -3.6f), fill(INK))
    canvas.drawPath(rounded(0.6f, -5f, 1.6f, 5f, 1.6f, 2.4f, 4.4f, -2.4f, 4.4f), fill(INK))
}
