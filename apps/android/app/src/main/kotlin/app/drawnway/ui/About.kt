package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.BuildConfig
import app.drawnway.Developer
import app.drawnway.Preferences
import app.drawnway.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        Component("Guava, JSpecify", "Apache-2.0"),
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
internal fun AboutDialog(
    developer: Developer,
    change: ((Preferences) -> Preferences) -> Unit,
    onDismiss: () -> Unit,
) {
    var licenses by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val links = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.about_tagline), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME))
                Text(stringResource(R.string.about_license))
                val publisher = stringResource(R.string.publisher_name)
                val contact = stringResource(R.string.publisher_contact)
                SelectionContainer { Text(stringResource(R.string.about_publisher, publisher, contact)) }
                Section(stringResource(R.string.about_map_data))
                Text(MAP_CREDITS)
                Text(stringResource(R.string.about_limits_credit))
                TextButton(onClick = { links.openOrSay(FIX_THE_MAP, context) }) { Text(stringResource(R.string.about_map_error)) }
                Section(stringResource(R.string.about_open_source))
                Column {
                    for (component in COMPONENTS) {
                        Text("${component.name} · ${component.license}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                TextButton(onClick = { licenses = true }) { Text(stringResource(R.string.about_licenses)) }
                SwitchRow(stringResource(R.string.developer_on), developer.on) { on ->
                    change { it.copy(developer = it.developer.copy(on = on)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
    if (licenses) LicensesDialog(onDismiss = { licenses = false })
}

/** The NOTICE and the license texts, in the English they are written in. */
@Composable
private fun LicensesDialog(onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val paragraphs by produceState(emptyList<String>()) {
        value =
            withContext(Dispatchers.IO) {
                LICENSE_FILES.flatMap { file ->
                    assets
                        .open("licenses/$file")
                        .bufferedReader()
                        .use { it.readText() }
                        .split("\n\n")
                }
            }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.about_licenses)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(paragraphs) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

private const val FIX_THE_MAP = "https://www.openstreetmap.org/fixthemap"
private val LICENSE_FILES = listOf("notice.txt", "apache-2.0.txt", "mit-bsd.txt", "mpl-2.0.txt", "rust-crates.txt")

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
