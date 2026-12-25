package app.drawnway.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.RefusedKind
import app.drawnway.RefusedListEditor
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.kind
import app.drawnway.placeText

/** The list: streets, spots and areas together. */
@Composable
internal fun RefusedOverview(
    editor: RefusedListEditor,
    entries: List<RefusedEntry>,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        RefusedBar(stringResource(R.string.refused_list_title), editor::back)
        EntryList(editor, entries, Modifier.weight(1f)) { adding = true }
    }
    if (adding) {
        AddDialog(
            onStreet = {
                adding = false
                editor.addStreet()
            },
            onStretch = {
                adding = false
                editor.addStretch()
            },
            onArea = {
                adding = false
                editor.addArea(null)
            },
            onDismiss = { adding = false },
        )
    }
}

private fun groupOf(kind: RefusedKind): Int =
    when (kind) {
        RefusedKind.Street -> R.string.refused_list_streets
        RefusedKind.Spot -> R.string.refused_list_spots
        RefusedKind.Area -> R.string.refused_list_areas
    }

@Composable
private fun EntryList(
    editor: RefusedListEditor,
    entries: List<RefusedEntry>,
    modifier: Modifier = Modifier,
    onAdd: () -> Unit,
) {
    LazyColumn(
        modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
    ) {
        if (entries.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.refused_list_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        item {
            Button(
                onClick = onAdd,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).heightIn(min = 56.dp),
            ) { Text(stringResource(R.string.refused_list_add)) }
        }
        item { ShareRow(editor, canShare = entries.isNotEmpty()) }
        for (kind in RefusedKind.entries) {
            val ofKind = entries.filter { it.place.kind() == kind }
            if (ofKind.isEmpty()) continue
            item(key = kind.name) { GroupTitle(stringResource(groupOf(kind))) }
            items(ofKind, key = { it.id.toLong() }) { entry -> EntryRow(editor, entry, shownName(entry, ofKind)) }
        }
    }
}

/** An entry with no name is told by its place, an area by its turn among the areas. */
@Composable
internal fun shownName(
    entry: RefusedEntry,
    ofKind: List<RefusedEntry>,
): String =
    entry.name ?: when (val place = entry.place) {
        is RefusedPlace.Spot -> placeText(place.point)
        is RefusedPlace.Area -> stringResource(R.string.refused_list_area_number, ofKind.indexOf(entry) + 1)
        is RefusedPlace.Street -> (place.stretch ?: place.points).firstOrNull()?.let { placeText(it) }.orEmpty()
    }

/** A tap on the name renames it. The switch keeps it without applying it. */
@Composable
private fun EntryRow(
    editor: RefusedListEditor,
    entry: RefusedEntry,
    name: String,
) {
    var renaming by rememberSaveable(entry.id.toLong()) { mutableStateOf(false) }
    var timing by rememberSaveable(entry.id.toLong()) { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 24.dp, end = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            EntryName(entry, name) { renaming = true }
            val hoursLabel = stringResource(R.string.refused_hours_of, name)
            TextButton(
                onClick = { timing = true },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = hoursLabel },
            ) { Text(hoursText(entry.hours)) }
        }
        val switchLabel = stringResource(R.string.refused_list_switch, name)
        Switch(
            checked = entry.enabled,
            onCheckedChange = { editor.edit(entry.id) { entry -> entry.copy(enabled = it) } },
            modifier = Modifier.semantics { contentDescription = switchLabel },
        )
        IconButton(onClick = { editor.delete(entry.id) }, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.refused_list_delete, name))
        }
    }
    if (timing) {
        RefusedHoursDialog(entry.hours, onDismiss = { timing = false }) {
            timing = false
            editor.edit(entry.id) { entry -> entry.copy(hours = it) }
        }
    }
    if (renaming) {
        NameDialog(
            title = stringResource(R.string.rename),
            current = entry.name.orEmpty(),
            onDismiss = { renaming = false },
        ) {
            renaming = false
            editor.rename(entry.id, it)
        }
    }
}

@Composable
private fun EntryName(
    entry: RefusedEntry,
    name: String,
    modifier: Modifier = Modifier,
    onRename: () -> Unit,
) {
    val street = entry.place as? RefusedPlace.Street
    val renames = Modifier.clickable(onClickLabel = stringResource(R.string.rename), role = Role.Button, onClick = onRename)
    val colors = MaterialTheme.colorScheme
    Column(
        verticalArrangement = Arrangement.Center,
        modifier =
            modifier
                .heightIn(min = 56.dp)
                // A street is known on a route by its name: under another it would be let through.
                .then(if (street == null) renames else Modifier),
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge, color = if (entry.enabled) colors.onSurface else colors.onSurfaceVariant)
        if (street?.stretch != null) {
            val part = if (street.oneWay) R.string.refused_list_part_one_way else R.string.refused_list_part
            Text(stringResource(part), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

/** What to add. A spot is added on the map, which the last line says. */
@Composable
private fun AddDialog(
    onStreet: () -> Unit,
    onStretch: () -> Unit,
    onArea: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.refused_list_add)) },
        text = {
            Column {
                MenuRow(stringResource(R.string.refused_list_add_street), onStreet)
                MenuRow(stringResource(R.string.refused_list_add_stretch), onStretch)
                MenuRow(stringResource(R.string.refused_list_add_area), onArea)
                Note(stringResource(R.string.refused_list_add_spot_hint))
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
