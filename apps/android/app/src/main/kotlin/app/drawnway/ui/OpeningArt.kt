package app.drawnway.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.vector.PathParser

/** The name is written with one pen, as the route is: each entry is one stroke of it, in order. */
internal const val NAME_WIDTH = 541f
internal const val NAME_HEIGHT = 124f
internal const val NAME_PEN = 13f

private const val LETTER_A = "M48 76 A24 24 0 1 0 0 76 A24 24 0 1 0 48 76|M48 52 V100"
private const val LETTER_W = "M0 52 L15 100 L31 56 L47 100 L62 52"

/** Letters and where each begins, in the units of [NAME_WIDTH]. Strokes of a letter are parted by a bar. */
private val NAME =
    listOf(
        0f to "M0 100 V28 H22 C50 28 64 44 64 64 C64 84 50 100 22 100 Z",
        88f to "M0 52 V100|M0 72 C2 58 12 50 26 52",
        126f to LETTER_A,
        194f to LETTER_W,
        278f to "M0 52 V100|M0 74 C0 60 9 51 22 51 C35 51 43 60 43 74 V100",
        341f to LETTER_W,
        423f to LETTER_A,
        493f to "M0 52 L23 99|M46 52 L20 110 C16 119 9 122 1 120",
    )

/** The route of the launcher icon, in the units of that drawing. */
internal const val MARK_ROUTE = "M110 404 C 170 340, 250 360, 240 290 C 232 230, 168 214, 200 170 C 228 132, 300 160, 340 126"
internal const val MARK_ARROW = "M0 -58 L42 46 L0 24 L-42 46 Z"

/** Streets around the mark, on a square of 1000 with the mark in the middle. No real place. */
private val AVENUES =
    listOf(
        "M-40 690 C 180 640, 330 560, 500 500 S 820 330, 1040 300",
        "M330 -40 C 350 200, 430 360, 500 500 S 640 820, 650 1040",
        "M-40 250 C 220 250, 420 170, 640 180 S 900 120, 1040 60",
    )

private val STREETS =
    listOf(
        "M-40 470 C 140 440, 260 380, 412 330",
        "M-40 830 C 220 780, 420 700, 580 660 S 860 540, 1040 500",
        "M-40 960 C 240 920, 460 830, 630 790 S 900 690, 1040 660",
        "M430 390 C 600 330, 800 230, 1040 180",
        "M100 -40 C 110 180, 190 420, 260 610 S 380 900, 390 1040",
        "M-20 100 C 10 340, 90 560, 130 670 S 230 940, 240 1040",
        "M560 -40 C 560 140, 640 330, 690 420 S 830 780, 850 1040",
        "M790 -40 C 790 90, 830 230, 870 340 S 960 700, 990 1040",
        "M180 640 C 210 730, 270 860, 300 905",
        "M590 660 C 690 700, 760 700, 800 720",
        "M345 90 C 440 80, 500 60, 562 60",
    )

/** One stroke of a drawing that can be shown up to a point. */
internal class Stroke(
    val path: Path,
) {
    private val measure = PathMeasure().apply { setPath(path, false) }
    val length: Float = measure.length

    /** Puts the first [share] of the stroke into [into]. */
    fun upTo(
        share: Float,
        into: Path,
    ) {
        into.reset()
        measure.getSegment(0f, length * share, into, true)
    }
}

internal class OpeningArt {
    val avenues = AVENUES.map(::parsed)
    val streets = STREETS.map(::parsed)
    val route = Stroke(parsed(MARK_ROUTE))
    val arrow = parsed(MARK_ARROW)
    val name =
        NAME.flatMap { (left, letter) ->
            letter.split('|').map { Stroke(parsed(it).apply { translate(Offset(left, 0f)) }) }
        }
}

private fun parsed(data: String): Path = PathParser().parsePathString(data).toPath()

/** How much of each stroke is on the paper once [written] of the whole is. The pen never lifts early. */
internal fun strokeShares(
    lengths: List<Float>,
    written: Float,
): List<Float> {
    var left = written.coerceIn(0f, 1f) * lengths.sum()
    return lengths.map { length ->
        val share = if (length > 0f) (left / length).coerceIn(0f, 1f) else 1f
        left -= length
        share
    }
}

/** Where a part of the scene that lasts from [from] to [to] is at [now], all as shares of the scene. */
internal fun partOf(
    now: Float,
    from: Float,
    to: Float,
): Float = ((now - from) / (to - from)).coerceIn(0f, 1f)
