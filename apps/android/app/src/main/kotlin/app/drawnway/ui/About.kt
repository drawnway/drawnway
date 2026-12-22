package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.BuildConfig
import app.drawnway.R

/** A component shipped inside the app, and the license it comes under. */
private data class Component(
    val name: String,
    val license: String,
)

/** Names and licenses are not translated: they are what the projects call themselves. */
private val COMPONENTS =
    listOf(
        Component("MapLibre Native", "BSD-2-Clause"),
        Component("Jetpack Compose, AndroidX", "Apache-2.0"),
        Component("Kotlin, kotlinx.coroutines", "Apache-2.0"),
        Component("Material icons", "Apache-2.0"),
        Component("Java Native Access", "Apache-2.0 or LGPL-2.1"),
        Component("UniFFI", "MPL-2.0"),
        Component("Fluent", "Apache-2.0 or MIT"),
        Component("roxmltree, serde_json, thiserror", "Apache-2.0 or MIT"),
        Component("zip", "MIT"),
        Component("flate2, miniz_oxide", "Apache-2.0, MIT or Zlib"),
        Component("memchr", "MIT or Unlicense"),
    )

private const val MAP_CREDITS = "© OpenStreetMap contributors (ODbL) · © OpenMapTiles · OpenFreeMap"

/** What the app is, who made the map, and the open source work inside it. */
@Composable
internal fun AboutDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.about_tagline), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME))
                Text(stringResource(R.string.about_license))
                Section(stringResource(R.string.about_map_data))
                Text(MAP_CREDITS)
                Section(stringResource(R.string.about_open_source))
                Column {
                    for (component in COMPONENTS) {
                        Text("${component.name} · ${component.license}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() },
    )
}

/** Asks before a file sent by another app takes the place of the route on screen. */
@Composable
internal fun ReplaceRouteDialog(
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.received_route_title)) },
        text = { Text(stringResource(R.string.received_route_text)) },
        confirmButton = { TextButton(onClick = onOpen) { Text(stringResource(R.string.open_received)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
