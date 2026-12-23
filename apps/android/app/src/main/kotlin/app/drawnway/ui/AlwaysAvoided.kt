package app.drawnway.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.KeptSpot
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point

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

/** What the rows of a road route need of the list of refused places. */
internal class AlwaysAvoided(
    val spots: List<KeptSpot> = emptyList(),
    val keep: (Point) -> Unit = {},
    val forget: (Point) -> Unit = {},
    val names: RoadNames = RoadNames(),
    val streets: List<AvoidedStreet> = emptyList(),
)

internal val LocalAlwaysAvoided = compositionLocalOf { AlwaysAvoided() }

@Composable
internal fun rememberAlwaysAvoided(
    spots: List<KeptSpot>,
    streets: List<AvoidedStreet>,
    roads: RoadActions,
): AlwaysAvoided {
    val names = remember { RoadNames() }
    return remember(spots, streets, roads) {
        AlwaysAvoided(spots, { roads.keep(it, names.of(it)) }, roads.forget, names, streets)
    }
}

/** On the row of an avoided road: whether every route stays off it. */
@Composable
internal fun AlwaysChip(
    kept: Boolean,
    enabled: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = kept,
        onClick = onClick,
        enabled = enabled,
        label = { Text(stringResource(R.string.avoid_always)) },
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
    )
}
