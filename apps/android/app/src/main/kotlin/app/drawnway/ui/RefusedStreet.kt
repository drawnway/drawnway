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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.RefusedListEditor
import app.drawnway.SAME_ROAD_M
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.nameAlong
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
            StreetField(search.text, search::write, search::look)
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

/** A street picked, all of it or a part, or a stretch of any road marked on the map. */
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
            dots = if (pick.partial) listOfNotNull(pick.marks.from, pick.marks.to) else listOfNotNull(pick.found?.point),
        )
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val tap = { at: Point -> picker.tap(at, map?.style?.let { roadNameAt(it, at) }) }
    val stretch = pick.part?.stretch
    LaunchedEffect(stretch) {
        // Of a street searched for, the name is known.
        val style = map?.style?.takeIf { pick.found == null && stretch != null } ?: return@LaunchedEffect
        picker.follows(nameAlong(stretch.orEmpty()) { roadNameAt(style, it, SAME_ROAD_M) })
    }
    RefusedEditScreen(
        title = pick.name ?: stringResource(R.string.refused_list_add_stretch),
        onBack = editor::back,
        map = { room -> RefusedMap(drawing, pick.look, tap, { map = it }, room) },
        footer = { StreetFooter(picker, pick) { middleOf(map)?.let(tap) } },
    ) {
        if (pick.found != null) {
            Column(Modifier.selectableGroup()) {
                Choice(stringResource(R.string.refused_list_whole), !pick.partial) { picker.choose(false) }
                Choice(stringResource(R.string.refused_list_only_part), pick.partial) { picker.choose(true) }
            }
        }
        if (pick.partial) PartChoices(picker, pick)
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
