package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.FolderActions
import app.drawnway.ListRow
import app.drawnway.R
import app.drawnway.SavedRoute

private val TARGET = 48.dp
private val ROW_HEIGHT = 64.dp
internal const val OPEN_CHEVRON = 90f

/** A folder of the list. A tap shows or hides its routes. */
@Composable
internal fun FolderRow(
    folder: ListRow.Folder,
    actions: FolderActions,
    onToggle: () -> Unit,
) {
    val shown = stringResource(if (folder.open) R.string.folder_open else R.string.folder_closed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_HEIGHT)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = shown },
    ) {
        Icon(painterResource(R.drawable.ic_folder), contentDescription = null, Modifier.padding(end = 12.dp).size(28.dp))
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(folder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val count = folder.routes.size
            Text(
                pluralStringResource(if (folder.inStages) R.plurals.folder_stages else R.plurals.folder_routes, count, count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            painterResource(R.drawable.ic_chevron),
            contentDescription = null,
            Modifier.size(24.dp).rotate(if (folder.open) OPEN_CHEVRON else 0f),
        )
        FolderMenu(folder, actions)
    }
}

@Composable
private fun FolderMenu(
    folder: ListRow.Folder,
    actions: FolderActions,
) {
    var open by remember { mutableStateOf(false) }
    var naming by rememberSaveable(folder.name) { mutableStateOf(false) }
    val label = stringResource(R.string.folder_options, folder.name)
    Box {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .sizeIn(minWidth = TARGET, minHeight = TARGET)
                    .clickable(role = Role.Button) { open = true }
                    .semantics { contentDescription = label },
        ) {
            Text("⋮", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val item: @Composable (Int, () -> Unit) -> Unit = { text, action ->
                FolderItem(text) {
                    open = false
                    action()
                }
            }
            if (folder.inStages) {
                item(R.string.stages_off) { actions.noStages(folder.name) }
            } else {
                item(R.string.stages_on) { actions.inStages(folder.name, folder.routes.map { it.id }) }
            }
            item(R.string.folder_rename) { naming = true }
            item(R.string.folder_undo) { actions.undo(folder.name) }
        }
    }
    if (naming) {
        NameDialog(stringResource(R.string.folder_rename), folder.name, onDismiss = { naming = false }) { name ->
            naming = false
            actions.rename(folder.name, name)
        }
    }
}

@Composable
private fun FolderItem(
    @StringRes text: Int,
    onClick: () -> Unit,
) = DropdownMenuItem(text = { Text(stringResource(text)) }, onClick = onClick)

/** Where a route is kept: a folder there is, a new one, or none. */
@Composable
internal fun FolderDialog(
    route: SavedRoute,
    routes: List<SavedRoute>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val folders = remember(routes) { routes.mapNotNull { it.folder?.name }.distinct().sorted() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_put)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (folder in folders) if (folder != route.folder?.name) MenuRow(folder) { onPick(folder) }
                if (route.folder != null) MenuRow(stringResource(R.string.folder_out)) { onPick(null) }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.folder_new)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(name) }, enabled = name.isNotBlank(), modifier = Modifier.heightIn(min = TARGET)) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * Brings the folder a route was just put in into view. The list keeps its place when a row comes
 * above the first one, so the route would seem to be gone.
 */
@Composable
internal fun ShowFilledFolder(
    list: LazyListState,
    routes: List<SavedRoute>,
    rows: List<ListRow>,
) {
    val sizes = remember(routes) { routes.mapNotNull { it.folder?.name }.groupingBy { it }.eachCount() }
    var before by remember { mutableStateOf(sizes) }
    LaunchedEffect(sizes) {
        val filled = sizes.keys.firstOrNull { sizes.getValue(it) > (before[it] ?: 0) }
        before = sizes
        val at = rows.indexOfFirst { it is ListRow.Folder && it.name == filled }
        if (at >= 0) list.animateScrollToItem(at)
    }
}
