package app.drawnway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry

/** What the rest of the app can see of the list, and ask of it. */
internal class RefusedHandle(
    val entries: List<RefusedEntry> = emptyList(),
    val open: () -> Unit = {},
    /** Keeps a spot at once, with the name of the place or street there when known. */
    val refuseSpot: (Point, String?) -> Unit = { _, _ -> },
    val addAreaAt: (Point) -> Unit = {},
    /** Marks a stretch of road that starts at a point, with the name of the road when known. */
    val addStretchAt: (Point, String?) -> Unit = { _, _ -> },
    /** Opens the search for a street to add, with its name already looked for. */
    val lookForStreet: (String) -> Unit = {},
)

internal val LocalRefused = compositionLocalOf { RefusedHandle() }

private val BADGE_AVOID = Color(0xFF9F1239)

/** The way into the list from the menu, with how many places are on it. */
@Composable
internal fun RefusedBadgeRow() {
    val refused = LocalRefused.current
    val wholeScreen = LocalWholeScreen.current
    val many =
        refused.entries.size
            .takeIf { it > 0 }
            ?.toString()
    BadgeRow(stringResource(R.string.refused_list_title), R.drawable.ic_set_avoid, BADGE_AVOID, many) { wholeScreen(refused.open) }
}

/** The way into the list from the settings. */
@Composable
internal fun RefusedMenuRow() {
    WholeScreenRow(stringResource(R.string.refused_list_title), LocalRefused.current.open)
}

/** On the card of a place: the ways to keep routes away from it. */
@Composable
internal fun RefuseHereButtons(
    point: Point,
    name: String?,
) {
    val refused = LocalRefused.current
    val roads = LocalAlwaysAvoided.current.names
    TextButton(
        onClick = {
            roads.note(point)
            refused.refuseSpot(point, name ?: roads.of(point))
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.refused_list_never_here)) }
    TextButton(
        onClick = {
            roads.note(point)
            refused.addStretchAt(point, roads.of(point))
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.refused_list_stretch_here)) }
    TextButton(onClick = { refused.addAreaAt(point) }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.refused_list_area_here))
    }
}

/** The top of a screen of the list: the way back and what the screen is. */
@Composable
internal fun RefusedBar(
    title: String,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .background(Navy)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(8.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = Color.White)
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            modifier = Modifier.padding(start = 8.dp).semantics { heading() },
        )
    }
}
