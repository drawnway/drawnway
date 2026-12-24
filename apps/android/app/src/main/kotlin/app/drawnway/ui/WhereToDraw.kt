package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** A free site where a route is drawn and saved as a file this app opens. Names are not translated. */
internal enum class DrawingSite(
    val label: String,
    val url: String,
    @param:StringRes val how: Int,
) {
    GraphHopper("GraphHopper Maps", "https://graphhopper.com/maps/?profile=car", R.string.draw_site_graphhopper),
    GpxStudio("gpx.studio", "https://gpx.studio/app", R.string.draw_site_gpx_studio),
    MyMaps("Google My Maps", "https://www.google.com/maps/d/", R.string.draw_site_my_maps),
}

/** The way to [WhereToDrawDialog] for who has no route yet. */
@Composable
internal fun WhereToDrawButton() {
    var shown by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { shown = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.where_to_draw))
    }
    if (shown) WhereToDrawDialog(onDismiss = { shown = false })
}

/** Where a route can be drawn, and how its file gets here. */
@Composable
internal fun WhereToDrawDialog(onDismiss: () -> Unit) {
    val links = LocalUriHandler.current
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.where_to_draw)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.draw_here, stringResource(R.string.draw_route)))
                for (site in DrawingSite.entries) {
                    OutlinedButton(
                        onClick = { links.openOrSay(site.url, context) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(site.label)
                    }
                    Text(stringResource(site.how), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(R.string.draw_then_open, stringResource(R.string.open_route)))
                Text(stringResource(R.string.file_virus_notice), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
