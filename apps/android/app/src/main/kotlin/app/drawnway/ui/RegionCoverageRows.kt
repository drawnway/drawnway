package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.RegionCoverage

/** What the map knows of a region, opened at a tap: where it knows nothing, no warning comes. */
@Composable
internal fun KnownThere(
    known: RegionCoverage,
    region: String,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(R.string.region_knows)
    val spoken = stringResource(R.string.region_do, region, label)
    TextButton(
        onClick = { open = !open },
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken },
    ) {
        Text(label)
        OpenChevron(open)
    }
    Reveal(open) {
        Column(Modifier.padding(end = 12.dp, bottom = 8.dp)) {
            val points = stringResource(R.string.region_knows_points, known.cameras.toInt(), known.signals.toInt(), known.tolls.toInt())
            val shares =
                listOf(
                    R.string.region_knows_limits to known.limits,
                    R.string.region_knows_lanes to known.lanes,
                    R.string.region_knows_surface to known.surface,
                    R.string.region_knows_lit to known.lit,
                    R.string.region_knows_width to known.width,
                ).map { (text, share) -> stringResource(text, share.toInt()) }
            val title = stringResource(R.string.region_knows_shares)
            for (line in listOf(points, title) + shares + stringResource(R.string.region_knows_note)) {
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
