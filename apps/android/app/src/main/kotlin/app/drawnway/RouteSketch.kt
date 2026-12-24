package app.drawnway

import app.drawnway.core.Point
import java.io.File
import java.io.IOException
import kotlin.math.cos

/** Next to each route file, its small drawing. */
internal const val SKETCH_SUFFIX = ".sketch"

/** A drawing has at most this many points, however long the route is. */
internal const val SKETCH_POINTS = 48
private const val SKETCH_TEXT_MAX = 2048

/**
 * The line as a small drawing: x and y pairs between 0 and 1, north up, with the shape kept
 * and centered. Empty when the line has no size to draw.
 */
internal fun sketchOf(line: List<Point>): List<Float> {
    if (line.size < 2) return emptyList()
    val count = minOf(line.size, SKETCH_POINTS)
    val picked = List(count) { line[it * (line.size - 1) / (count - 1)] }
    // East to west shrinks away from the equator: without this a route in Oslo looks stretched.
    val shrink = cos(Math.toRadians(picked.sumOf { it.lat } / count))
    // A line across the 180th meridian is laid out on the side it starts on, or it would
    // be drawn as wide as the world.
    val start = picked.first().lng
    val xs = picked.map { (start + (it.lng - start + HALF_TURN).mod(FULL_TURN) - HALF_TURN) * shrink }
    val ys = picked.map { it.lat }
    val width = xs.max() - xs.min()
    val height = ys.max() - ys.min()
    val span = maxOf(width, height)
    if (span <= 0.0 || !span.isFinite()) return emptyList()
    val left = xs.min() - (span - width) / 2
    val bottom = ys.min() - (span - height) / 2
    return buildList(count * 2) {
        for (index in 0 until count) {
            add(((xs[index] - left) / span).toFloat())
            add((1 - (ys[index] - bottom) / span).toFloat())
        }
    }
}

internal fun sketchText(sketch: List<Float>): String = sketch.joinToString(",")

/** Reads a drawing from its file. Anything that is not a drawing gives an empty one. */
internal fun sketchFrom(text: String): List<Float> {
    val numbers =
        text
            .take(SKETCH_TEXT_MAX)
            .split(',')
            .take(SKETCH_POINTS * 2)
            .map { it.trim().toFloatOrNull()?.takeIf(Float::isFinite) ?: return emptyList() }
    return if (numbers.size < 2 * 2 || numbers.size % 2 != 0) emptyList() else numbers.map { it.coerceIn(0f, 1f) }
}

private const val HALF_TURN = 180.0
private const val FULL_TURN = 360.0

internal fun File.writeSketch(
    id: String,
    shape: List<Float>,
): List<Float> {
    File(this, id + SKETCH_SUFFIX).writeAtomically(sketchText(shape).toByteArray())
    return shape
}

/** A drawing that cannot be read is no drawing: the list still shows the route. */
internal fun File.readSketch(id: String): List<Float> =
    try {
        File(this, id + SKETCH_SUFFIX).takeIf(File::isFile)?.let { sketchFrom(it.readText()) }.orEmpty()
    } catch (_: IOException) {
        emptyList()
    }
