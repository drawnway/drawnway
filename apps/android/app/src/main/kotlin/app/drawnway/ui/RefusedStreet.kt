package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.RefusedListEditor
import app.drawnway.core.RefusedEntry
import org.maplibre.android.maps.MapLibreMap

@Composable
internal fun RefusedStreetSearch(editor: RefusedListEditor) {
    val search = editor.search
    Column(Modifier.fillMaxSize()) {
        RefusedBar(stringResource(R.string.refused_list_add_street), editor::back)
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
        ) {
            OutlinedTextField(
                value = search.text,
                onValueChange = search::write,
                label = { Text(stringResource(R.string.avoid_street_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search.look() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = search::look,
                enabled = search.ready,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.place_search))
            }
            FoundList(search.found, search.searching, editor::pickStreet)
        }
    }
}

/** A street picked: all of it, or a part marked on the map or by house numbers. */
@Composable
internal fun RefusedStreetScreen(
    editor: RefusedListEditor,
    entries: List<RefusedEntry>,
) {
    val picker = editor.street
    val pick = picker.pick.collectAsStateWithLifecycle().value ?: return
    val drawing =
        RefusedDrawing(
            areas = areasOf(entries),
            path = if (pick.partial) pick.part?.stretch.orEmpty() else emptyList(),
            dots = if (pick.partial) listOfNotNull(pick.marks.from, pick.marks.to) else listOf(pick.found.point),
        )
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    RefusedEditScreen(
        title = pick.found.name,
        onBack = editor::back,
        map = { room -> RefusedMap(drawing, pick.look.ifEmpty { listOf(pick.found.point) }, picker::tap, { map = it }, room) },
    ) {
        Column(Modifier.selectableGroup()) {
            Choice(stringResource(R.string.refused_list_whole), !pick.partial) { picker.choose(false) }
            Choice(stringResource(R.string.refused_list_only_part), pick.partial) { picker.choose(true) }
        }
        if (pick.partial) PartChoices(picker, pick) { middleOf(map)?.let(picker::tap) }
        if (pick.busy && !pick.partial) Status(stringResource(R.string.place_searching))
        Button(
            onClick = picker::save,
            enabled = pick.canSave,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 56.dp),
        ) { Text(stringResource(R.string.save)) }
    }
}

/** A line said by a screen reader as it changes. */
@Composable
internal fun Status(
    text: String,
    isError: Boolean = false,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}
