package app.drawnway.ui

import android.graphics.Canvas
import android.graphics.RectF

private const val JACKET = 0xFF2B3542.toInt()
private const val METAL = 0xFFB8C4D2.toInt()
private const val HELMET_Y = 45f
private const val BAR_Y = 27f

/** A vehicle with a rider on it, seen from straight above. Values in a 100 by 100 box. */
internal class RiderShape(
    val barHalf: Float,
    val mirrors: Boolean,
    val tyreHalf: Float,
    /** Half the width of the body between the wheels. Null for the bare frame of a bicycle. */
    val bodyHalf: Float?,
    /** The rider wears the color of the vehicle, as on a bicycle, or a dark jacket. */
    val jersey: Boolean,
    /** A case behind the seat, as on a scooter. */
    val case: Boolean = false,
    val helmet: Float = 9.5f,
)

internal val MOTORCYCLE = RiderShape(barHalf = 19f, mirrors = true, tyreHalf = 4.6f, bodyHalf = 8.5f, jersey = false)
internal val SCOOTER = RiderShape(barHalf = 15f, mirrors = true, tyreHalf = 3.6f, bodyHalf = 10.5f, jersey = false, case = true)
internal val BICYCLE = RiderShape(barHalf = 14f, mirrors = false, tyreHalf = 1.8f, bodyHalf = null, jersey = true, helmet = 8.5f)

/** Draws the rider and what is ridden, and returns the height of the middle of the helmet. */
internal fun Pens.drawRider(
    canvas: Canvas,
    color: Int,
    rider: RiderShape,
): Float {
    canvas.drawOval(RectF(CENTER - 15f, 16f, CENTER + 18f, 96f), fill(0x24000000))
    drawMachine(canvas, color, rider)
    val top = if (rider.jersey) color else JACKET
    // Arms out to the grips, then the shoulders over them.
    for (side in floatArrayOf(-1f, 1f)) {
        canvas.drawLine(CENTER + side * 12f, HELMET_Y, CENTER + side * (rider.barHalf - 2f), BAR_Y + 1f, stroke(shade(top, 0.4f), 6.6f))
        canvas.drawLine(CENTER + side * 12f, HELMET_Y, CENTER + side * (rider.barHalf - 2f), BAR_Y + 1f, stroke(top, 4.6f))
    }
    val shoulders = RectF(CENTER - 15.5f, HELMET_Y - 6f, CENTER + 15.5f, HELMET_Y + 11f)
    canvas.drawOval(shoulders, body(top, shoulders.left, shoulders.right))
    canvas.drawOval(shoulders, outline(top))
    val helmet = if (rider.jersey) 0xFFF4F7FA.toInt() else color
    canvas.drawCircle(CENTER, HELMET_Y, rider.helmet, body(helmet, CENTER - rider.helmet, CENTER + rider.helmet))
    canvas.drawCircle(CENTER, HELMET_Y, rider.helmet, fade(HELMET_Y - rider.helmet, HELMET_Y + 3f, 0x66FFFFFF, 0x00FFFFFF))
    canvas.drawCircle(CENTER, HELMET_Y, rider.helmet, outline(helmet))
    return HELMET_Y
}

/** The wheels, the body between them, the handlebar and what is carried behind the seat. */
private fun Pens.drawMachine(
    canvas: Canvas,
    color: Int,
    rider: RiderShape,
) {
    val tyre = rider.tyreHalf
    canvas.drawRoundRect(RectF(CENTER - tyre, 6f, CENTER + tyre, 30f), tyre, tyre, fill(TYRE))
    canvas.drawRoundRect(RectF(CENTER - tyre, 70f, CENTER + tyre, 94f), tyre, tyre, fill(TYRE))
    val half = rider.bodyHalf
    if (half == null) {
        canvas.drawLine(CENTER, 26f, CENTER, 76f, stroke(shade(color, 0.7f), 2.4f))
    } else {
        val body =
            rounded(
                6f,
                CENTER - half * 0.6f,
                20f,
                CENTER + half * 0.6f,
                20f,
                CENTER + half,
                40f,
                CENTER + half * 0.8f,
                82f,
                CENTER - half * 0.8f,
                82f,
                CENTER - half,
                40f,
            )
        canvas.drawPath(body, body(color, CENTER - half, CENTER + half))
        canvas.drawPath(body, fade(20f, 44f, 0x4DFFFFFF, 0x00FFFFFF))
        canvas.drawPath(body, outline(color))
        canvas.drawRoundRect(RectF(CENTER - 4f, 78.5f, CENTER + 4f, 81.5f), 1.4f, 1.4f, fill(TAIL_LIGHT))
    }
    canvas.drawLine(CENTER - rider.barHalf, BAR_Y, CENTER + rider.barHalf, BAR_Y, stroke(TYRE, 4.2f))
    canvas.drawLine(CENTER - rider.barHalf + 4f, BAR_Y, CENTER + rider.barHalf - 4f, BAR_Y, stroke(METAL, 1.8f))
    if (rider.mirrors) {
        for (x in floatArrayOf(CENTER - rider.barHalf - 1f, CENTER + rider.barHalf + 1f)) {
            canvas.drawCircle(x, BAR_Y - 5f, 3f, fill(shade(color, 0.8f)))
            canvas.drawCircle(x, BAR_Y - 5f, 3f, stroke(shade(color, 0.4f), 1f))
        }
    }
    if (rider.case) {
        val case = RectF(CENTER - 9f, 68f, CENTER + 9f, 84f)
        canvas.drawRoundRect(case, 4.5f, 4.5f, body(shade(color, 0.9f), case.left, case.right))
        canvas.drawRoundRect(case, 4.5f, 4.5f, outline(color))
    }
}
