package app.drawnway.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.KeptSpot
import app.drawnway.MAX_KEPT_AVOIDED
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.core.Point
import app.drawnway.placeText

/**
 * The names of the streets under the spots pressed, read from the map tiles already loaded, so
 * naming a spot asks nothing of the network. Used from the main thread.
 */
internal class RoadNames {
    /** Set by the map while it has a style to read. */
    var read: ((Point) -> String?)? = null
    private val noted = mutableMapOf<Point, String>()

    /** Reads the street while the spot is on screen: later the map may show another part. */
    fun note(spot: Point) {
        read?.invoke(spot)?.let { noted[spot] = it }
    }

    fun of(spot: Point): String? = noted[spot]
}

/** The roads always avoided, and what can be done with them. */
internal class AlwaysAvoided(
    val spots: List<KeptSpot> = emptyList(),
    val keep: (Point) -> Unit = {},
    val forget: (Point) -> Unit = {},
    val names: RoadNames = RoadNames(),
)

internal val LocalAlwaysAvoided = compositionLocalOf { AlwaysAvoided() }

@Composable
internal fun rememberAlwaysAvoided(
    spots: List<KeptSpot>,
    roads: RoadActions,
): AlwaysAvoided {
    val names = remember { RoadNames() }
    return remember(spots, roads) { AlwaysAvoided(spots, { roads.keep(it, names.of(it)) }, roads.forget, names) }
}

internal fun spotName(spot: KeptSpot): String = spot.name ?: placeText(spot.point)

/** On the row of an avoided spot: whether every route stays off it. */
@Composable
internal fun AlwaysChip(
    spot: Point,
    number: Int,
    busy: Boolean,
) {
    val always = LocalAlwaysAvoided.current
    val kept = always.spots.any { it.point == spot }
    val label = stringResource(R.string.avoid_always_row, number)
    FilterChip(
        selected = kept,
        onClick = { if (kept) always.forget(spot) else always.keep(spot) },
        enabled = !busy && (kept || always.spots.size < MAX_KEPT_AVOIDED),
        label = { Text(stringResource(R.string.avoid_always)) },
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
    )
}

/** In the settings: every road always avoided, each with a way to remove it. */
@Composable
internal fun AlwaysAvoidedSection() {
    val always = LocalAlwaysAvoided.current
    if (always.spots.isEmpty()) return
    GroupTitle(stringResource(R.string.avoid_always_title))
    for (spot in always.spots) {
        val name = spotName(spot)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 24.dp, end = 12.dp),
        ) {
            Text(
                name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { always.forget(spot.point) }, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.avoid_always_remove, name))
            }
        }
    }
}
