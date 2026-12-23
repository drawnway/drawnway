package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/** The side of the map the picture of a junction stands on. */
internal enum class PictureSide { Left, Right }

/** The side and the width of the picture, in pixels. */
internal data class PicturePlace(
    val side: PictureSide,
    val widthPx: Float,
)

/** The route is kept clear from the vehicle to this far past the turn. */
private const val PAST_TURN_M = 150.0

/** Beside the banner the picture may take this much of its column. */
private const val COLUMN_SHARE = 0.56f
private val MAX_WIDTH = 260.dp

/** Under a banner across the map, the middle is left to the road ahead of the vehicle. */
private val ROAD_AHEAD = 72.dp

/** The least between the middle of the route line and the picture: half the line, and the map gliding under it. */
private val CLEAR = 20.dp

/** The width over the height of the picture. */
internal const val PICTURE_SHAPE = 1.12f

/** The widest the picture may be in a column [slotPx] wide, [aside] the free map or across it. */
internal fun Density.pictureWidth(
    slotPx: Float,
    aside: Boolean,
): Float = minOf(MAX_WIDTH.toPx(), if (aside) slotPx * COLUMN_SHARE else (slotPx - ROAD_AHEAD.toPx()) / 2).coerceAtLeast(0f)

/**
 * The side of [slot] where a picture of this [size] leaves [way], the route on the screen, in
 * sight, or null where neither does. It stays on the side it is on while that one is free, and
 * asks for twice the room to go to another, so that it does not jump to and fro.
 */
internal fun pictureSide(
    way: List<Offset>,
    slot: Rect,
    size: Size,
    clearPx: Float,
    preferred: PictureSide,
    now: PictureSide? = null,
): PictureSide? {
    val other = PictureSide.entries.first { it != preferred }
    return listOfNotNull(now, preferred, other).firstOrNull { side ->
        val left = if (side == PictureSide.Left) slot.left else slot.right - size.width
        val taken = Rect(Offset(left, slot.top), size).inflate(if (side == now) clearPx else 2 * clearPx)
        way.zipWithNext().none { (from, to) -> taken.isCrossedBy(from, to) }
    }
}

/** Whether any of the straight line between two points is inside, also with both ends outside. */
private fun Rect.isCrossedBy(
    from: Offset,
    to: Offset,
): Boolean {
    val across = inside(from.x, to.x, left, right)
    val down = inside(from.y, to.y, top, bottom)
    return maxOf(across.start, down.start) <= minOf(across.endInclusive, down.endInclusive)
}

/** The part of the way from [from] to [to], from 0 to 1, that is between two edges. Empty when none is. */
private fun inside(
    from: Float,
    to: Float,
    low: Float,
    high: Float,
): ClosedFloatingPointRange<Float> {
    val length = to - from
    if (length == 0f) return if (from in low..high) 0f..1f else 1f..0f
    val first = (low - from) / length
    val second = (high - from) / length
    return maxOf(0f, minOf(first, second))..minOf(1f, maxOf(first, second))
}

/**
 * Keeps the picture of a junction off the route ahead: with each position it looks where the
 * route runs on the screen and puts the picture where it does not, or takes it away.
 */
@Composable
internal fun JunctionPlace(
    map: MapLibreMap?,
    drive: StateFlow<DriveState?>,
    route: MeasuredLine?,
    junction: JunctionState?,
    /** The banner and the picture stand in a column beside the free map. */
    aside: Boolean,
    /** Where the map starts on the screen, read when it is needed. */
    mapAt: () -> Offset,
) {
    val screen = LocalLifecycleOwner.current
    val density = LocalDensity.current
    LaunchedEffect(map, drive, route, junction, aside, density, screen) {
        val target = junction ?: return@LaunchedEffect
        target.place = null
        if (map == null || route == null) return@LaunchedEffect
        val clear = with(density) { CLEAR.toPx() }
        screen.whileShown {
            // Nothing is worked out while there is no picture.
            snapshotFlow { target.view }.collectLatest { view ->
                target.place = null
                if (view == null) return@collectLatest
                // Away from where the route leaves the junction.
                val preferred = if ((view.route.lastOrNull()?.x ?: 0f) > 0f) PictureSide.Left else PictureSide.Right
                combine(drive, snapshotFlow { target.slot to mapAt() }, ::Pair).collect { (state, screenAt) ->
                    val (slot, origin) = screenAt
                    val width = density.pictureWidth(slot.width, aside)
                    val way = if (state == null || width <= 0f) emptyList() else wayAhead(map, route, state, origin)
                    val size = Size(width, width / PICTURE_SHAPE)
                    val side = if (way.isEmpty()) null else pictureSide(way, slot, size, clear, preferred, target.place?.side)
                    target.place = side?.let { PicturePlace(it, width) }
                }
            }
        }
    }
}

/** The route from the vehicle to past the next turn, as it is on the screen now. */
private fun wayAhead(
    map: MapLibreMap,
    route: MeasuredLine,
    state: DriveState,
    origin: Offset,
): List<Offset> {
    val from = route.traveled(state.remainingM) ?: return emptyList()
    val next = state.next ?: return emptyList()
    return route.slice(from, from + next.distanceM + PAST_TURN_M).map { point: Point ->
        val at = map.projection.toScreenLocation(LatLng(point.lat, point.lng))
        Offset(at.x, at.y) + origin
    }
}
