package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp

/** What is said over the map, what the driver needs first at the top. The order on screen is another matter. */
internal enum class MapRank(
    /** One of the notices, which take turns: one glance reads one of them. */
    val notice: Boolean,
) {
    Turn(notice = false),
    Gps(notice = true),

    /** A download the driver asked for before a trip, told beside whatever the GPS has to say. */
    Asked(notice = false),
    Alert(notice = true),
    Zone(notice = true),
    WayBack(notice = true),
    Advice(notice = true),
    Download(notice = true),
    Nearby(notice = false),
}

/**
 * The places in a list, by [ranks], of what fits in [room] when each takes one of the [heights] and
 * [gap] goes between two. What matters more is given its room first, and the first of all always
 * shows. Of the notices only the one that matters most shows, and the next takes its place once it
 * is gone. Something with no height takes no gap either.
 */
internal fun fitting(
    heights: List<Int>,
    ranks: List<MapRank>,
    room: Int,
    gap: Int,
): Set<Int> {
    val shown = HashSet<Int>()
    var used = 0
    for (index in heights.indices.filter { heights[it] > 0 }.sortedBy { ranks[it] }) {
        val needed = heights[index] + if (shown.isEmpty()) 0 else gap
        val waits = ranks[index].notice && shown.any { ranks[it].notice }
        if (shown.isEmpty() || (!waits && used + needed <= room)) {
            shown += index
            used += needed
        }
    }
    return shown
}

private data class Ranked(
    val rank: MapRank,
    val alignment: Alignment.Horizontal,
) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = this@Ranked
}

/** One of the things in a [RankedColumn]. It may show nothing at all. */
@Composable
internal fun RankedItem(
    rank: MapRank,
    alignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    content: @Composable () -> Unit,
) {
    Box(Ranked(rank, alignment)) { content() }
}

/**
 * A column with one notice at a time that never grows past the height it is given: what does not
 * fit waits, the least needed first. Over the map that height ends above the vehicle, so whatever comes up at the
 * same time, nothing covers it and nothing is drawn over something else.
 */
@Composable
internal fun RankedColumn(
    gap: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        // Each is as tall as it needs. Held to the height left, the turn would lose its lower half.
        val free = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
        val placed = measurables.map { it.measure(free) }
        val asked = measurables.map { it.parentData as Ranked }
        val space = gap.roundToPx()
        val shown = fitting(placed.map(Placeable::height), asked.map(Ranked::rank), constraints.maxHeight, space)
        val width = placed.filterIndexed { index, _ -> index in shown }.maxOfOrNull(Placeable::width) ?: 0
        val height = shown.sumOf { placed[it].height } + space * (shown.size - 1).coerceAtLeast(0)
        val whole = width.coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(whole, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var top = 0
            for (index in shown.sorted()) {
                val item = placed[index]
                item.place(asked[index].alignment.align(item.width, whole, layoutDirection), top)
                top += item.height + space
            }
        }
    }
}
