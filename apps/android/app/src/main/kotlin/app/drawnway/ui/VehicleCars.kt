package app.drawnway.ui

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import app.drawnway.VehicleTheme

private const val GLASS_FAR = 0xFF3B5878.toInt()
private const val GLASS_NEAR = 0xFF142031.toInt()
private const val HEADLIGHT = 0xFFFFF4C7.toInt()
private const val LIGHT_STRIP = 0xFF7D1820.toInt()
private const val GLASS_INSET = 3.2f
private const val ROOF_INSET = 6.4f

/**
 * A car seen from straight above, heading up the screen: the view that reads the same whichever
 * way the map is turned. All values are in a 100 by 100 box, down the screen.
 */
internal class CarShape(
    val top: Float,
    val bottom: Float,
    val half: Float,
    /** Half the width of the nose, narrower than the body. */
    val nose: Float,
    val glassTop: Float,
    val roofTop: Float,
    val roofBottom: Float,
    val glassBottom: Float,
    val rails: Boolean = false,
    /** Where an open load bed begins, behind the cabin. */
    val bed: Float? = null,
    val corner: Float = 8.5f,
    /** A spare wheel carried on the back, and tyres that stand out from the body. */
    val rugged: Boolean = false,
    /** A wing across the tail and a stripe down the middle. */
    val racing: Boolean = false,
)

internal val HATCH = CarShape(16f, 86f, 20f, 14.5f, 34f, 45f, 70f, 79f)
internal val SEDAN = CarShape(10f, 90f, 20f, 14f, 31f, 42f, 62f, 73f)
internal val SUV = CarShape(9f, 91f, 22f, 16.5f, 29f, 40f, 73f, 82f, rails = true)
internal val OFF_ROAD = CarShape(11f, 87f, 21f, 18.5f, 33f, 40f, 74f, 79f, corner = 4.5f, rugged = true)
internal val SPORTS = CarShape(6f, 94f, 23f, 15f, 38f, 47f, 60f, 72f, corner = 11f, racing = true)
internal val PICKUP = CarShape(7f, 93f, 21.5f, 16f, 27f, 37f, 50f, 56f, bed = 60f)
internal val VAN = CarShape(8f, 92f, 22f, 19f, 17f, 27f, 88f, 88f, corner = 5.5f)

/** Draws one car, in the order the paint goes on: shadow, wheels, body, glass, roof, lights. */
internal class CarPainter(
    private val canvas: Canvas,
    private val pens: Pens,
    private val color: Int,
    private val car: CarShape,
) {
    private val left = CENTER - car.half
    private val right = CENTER + car.half

    private val outline: Path =
        run {
            val middle = (car.top + car.bottom) / 2
            rounded(
                car.corner,
                CENTER - car.nose,
                car.top,
                CENTER + car.nose,
                car.top,
                right,
                car.top + 13f,
                right + 0.7f,
                middle,
                right,
                car.bottom - 9f,
                right - 5f,
                car.bottom,
                left + 5f,
                car.bottom,
                left,
                car.bottom - 9f,
                left - 0.7f,
                middle,
                left,
                car.top + 13f,
            )
        }

    /** Draws the car and returns the height of the middle of its roof. */
    fun draw(theme: VehicleTheme): Float {
        canvas.withTranslation(1.2f, 3.2f) {
            drawPath(outline, pens.stroke(0x1A000000, 4.5f))
            drawPath(outline, pens.fill(0x47000000))
        }
        wheelsAndMirrors()
        canvas.drawPath(outline, pens.body(color, left, right))
        // Light from the front, as on a car driving into the day.
        canvas.drawPath(outline, pens.fade(car.top, car.glassTop + 6f, 0x4DFFFFFF, 0x00FFFFFF))
        canvas.drawPath(outline, pens.fade(car.glassBottom, car.bottom, 0x00000000, 0x2E000000))
        car.bed?.let(::bed)
        if (car.racing) racing()
        cabin()
        lights()
        canvas.drawPath(outline, pens.outline(color))
        val boot = if (car.bottom - car.glassBottom > 9f) (car.glassBottom + car.bottom) / 2 - 1f else car.bottom - 7f
        pens.drawGarland(canvas, theme, left + 3.5f, right - 3.5f, boot)
        return (car.roofTop + car.roofBottom) / 2
    }

    private fun wheelsAndMirrors() {
        val out = if (car.rugged) 4.2f else 1.9f
        for (y in floatArrayOf(car.top + 13f, car.bottom - 25f)) {
            canvas.drawRoundRect(RectF(left - out, y, left + 4f, y + 13f), 2.6f, 2.6f, pens.fill(TYRE))
            canvas.drawRoundRect(RectF(right - 4f, y, right + out, y + 13f), 2.6f, 2.6f, pens.fill(TYRE))
        }
        if (car.rugged) {
            canvas.drawRoundRect(RectF(CENTER - 9f, car.bottom - 3f, CENTER + 9f, car.bottom + 5.5f), 3.4f, 3.4f, pens.fill(TYRE))
        }
        val y = car.glassTop + 1.5f
        for (side in floatArrayOf(-1f, 1f)) {
            val edge = CENTER + side * (car.half - 0.6f)
            val mirror = rounded(1.6f, edge, y, edge + side * 5.4f, y + 1.4f, edge + side * 5f, y + 4.6f, edge, y + 3.6f)
            canvas.drawPath(mirror, pens.fill(shade(color, 0.8f)))
            canvas.drawPath(mirror, pens.stroke(shade(color, 0.4f), 1f))
        }
    }

    /** The glass all around, the roof on it, and the pillars that hold the roof. */
    private fun cabin() {
        val inner = glass()

        val roofHalf = car.half - ROOF_INSET
        val pillar = pens.stroke(color, 1.8f)
        for (side in floatArrayOf(-1f, 1f)) {
            canvas.drawLine(CENTER + side * roofHalf, car.roofTop + 1.5f, CENTER + side * (inner - 1.2f), car.glassTop + 0.8f, pillar)
            if (car.glassBottom - car.roofBottom > 3f) {
                canvas
                    .drawLine(
                        CENTER + side * roofHalf,
                        car.roofBottom - 1.5f,
                        CENTER + side * (inner - 1.4f),
                        car.glassBottom - 0.8f,
                        pillar,
                    )
            }
        }
        val roof =
            rounded(
                4f,
                CENTER - roofHalf,
                car.roofTop,
                CENTER + roofHalf,
                car.roofTop,
                CENTER + roofHalf,
                car.roofBottom,
                CENTER - roofHalf,
                car.roofBottom,
            )
        canvas.drawPath(roof, pens.body(shade(color, 1.05f), CENTER - roofHalf, CENTER + roofHalf))
        canvas.drawPath(roof, pens.fade(car.roofTop, car.roofBottom, 0x40FFFFFF, 0x00FFFFFF))
        canvas.drawPath(roof, pens.stroke(shade(color, 0.62f), 0.8f))
        if (car.rails) {
            val rail = pens.stroke(shade(color, 0.45f), 1.4f)
            canvas.drawLine(CENTER - roofHalf + 2.2f, car.roofTop + 4f, CENTER - roofHalf + 2.2f, car.roofBottom - 4f, rail)
            canvas.drawLine(CENTER + roofHalf - 2.2f, car.roofTop + 4f, CENTER + roofHalf - 2.2f, car.roofBottom - 4f, rail)
        }
    }

    /** Draws the glass and returns half its width. */
    private fun glass(): Float {
        val inner = car.half - GLASS_INSET
        val glass =
            rounded(
                4.2f,
                CENTER - inner + 1.4f,
                car.glassTop,
                CENTER + inner - 1.4f,
                car.glassTop,
                CENTER + inner,
                car.roofTop + 3f,
                CENTER + inner,
                car.roofBottom - 2f,
                CENTER + inner - 1.6f,
                car.glassBottom,
                CENTER - inner + 1.6f,
                car.glassBottom,
                CENTER - inner,
                car.roofBottom - 2f,
                CENTER - inner,
                car.roofTop + 3f,
            )
        canvas.drawPath(glass, pens.fade(car.glassTop, car.glassBottom, GLASS_FAR, GLASS_NEAR))
        // The sky in the windscreen.
        val shine =
            rounded(
                1.2f,
                CENTER - inner + 4f,
                car.glassTop + 1.8f,
                CENTER - 1f,
                car.glassTop + 1.8f,
                CENTER - 4f,
                car.roofTop - 1.6f,
                CENTER - inner + 3.4f,
                car.roofTop - 1.6f,
            )
        canvas.drawPath(shine, pens.fill(0x33FFFFFF))
        return inner
    }

    private fun lights() {
        for (side in floatArrayOf(-1f, 1f)) {
            val head =
                rounded(
                    1.3f,
                    CENTER + side * (car.nose - 8f),
                    car.top + 1.4f,
                    CENTER + side * (car.nose - 1f),
                    car.top + 1.8f,
                    CENTER + side * (car.nose + 2.2f),
                    car.top + 5.6f,
                    CENTER + side * (car.nose - 6.5f),
                    car.top + 4f,
                )
            canvas.drawPath(head, pens.fill(HEADLIGHT))
            canvas.drawPath(head, pens.stroke(shade(color, 0.5f), 0.6f))
            val x = CENTER + side * (car.half - 4.4f)
            val lamp = RectF(minOf(x, x - side * 8.5f), car.bottom - 4.4f, maxOf(x, x - side * 8.5f), car.bottom - 1.5f)
            canvas.drawRoundRect(lamp, 1.4f, 1.4f, pens.fill(TAIL_LIGHT))
        }
        canvas.drawLine(CENTER - car.half + 13f, car.bottom - 3f, CENTER + car.half - 13f, car.bottom - 3f, pens.stroke(LIGHT_STRIP, 1.3f))
    }

    /** A pale stripe from nose to tail, and the wing that stands across the tail. */
    private fun racing() {
        canvas.withClip(outline) {
            drawRect(CENTER - 4.6f, 0f, CENTER - 1f, UNIT, pens.fill(0x66FFFFFF))
            drawRect(CENTER + 1f, 0f, CENTER + 4.6f, UNIT, pens.fill(0x66FFFFFF))
        }
        val wing = RectF(left - 1.2f, car.bottom - 12.5f, right + 1.2f, car.bottom - 7.5f)
        canvas.drawRoundRect(wing, 2.2f, 2.2f, pens.fill(shade(color, 0.42f)))
        canvas.drawRoundRect(wing, 2.2f, 2.2f, pens.stroke(shade(color, 0.3f), 0.8f))
    }

    /** The load bed of a pickup: a dark tub with a ribbed floor. */
    private fun bed(from: Float) {
        val tub = RectF(left + 3.2f, from, right - 3.2f, car.bottom - 6.5f)
        canvas.drawRoundRect(tub, 3f, 3f, pens.fill(shade(color, 0.4f)))
        val floor = RectF(tub.left + 2f, tub.top + 2f, tub.right - 2f, tub.bottom - 2f)
        canvas.drawRoundRect(floor, 2f, 2f, pens.fill(0xFF2A323D.toInt()))
        val rib = pens.stroke(0xFF3C4653.toInt(), 0.9f)
        for (x in floatArrayOf(-8f, 0f, 8f)) canvas.drawLine(CENTER + x, floor.top + 2f, CENTER + x, floor.bottom - 2f, rib)
    }
}
