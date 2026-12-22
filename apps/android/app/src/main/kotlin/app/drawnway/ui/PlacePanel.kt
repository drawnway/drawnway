package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.MAX_PLACE_TEXT
import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.PlaceSearch
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.core.FoundPlace
import app.drawnway.core.PlaceReadException
import app.drawnway.core.Point
import app.drawnway.placeText
import kotlinx.coroutines.launch

/** What the screen can do with a place. One value, so it is passed down whole. */
class PlaceActions(
    /** Shows the place a text names. Answers why not, or null when it is on screen. */
    val show: (String) -> PlaceReadException?,
    /** Shows the point pressed on the map. */
    val pin: (Point) -> Unit,
    /** Looks for places by what they are called. Asks a service on the network. */
    val find: suspend (String) -> PlaceSearch,
    /** Shows a place the search found. */
    val showFound: (FoundPlace) -> Unit,
    /** Asks for the way to the place along the roads and opens it as a route. */
    val routeTo: (PlacePin) -> Unit,
    /** Shows a saved place, by its id. */
    val open: (String) -> Unit,
    val close: () -> Unit,
    /** Makes the place the destination of a trip, ready to start. */
    val headFor: (PlacePin) -> Unit,
    /** Saves a place under a name. */
    val save: (PlacePin, String) -> Unit,
    val forget: (String) -> Unit,
    /** Marks a saved place as home or work, or takes the mark away with a null id. */
    val mark: (PlaceMark, String?) -> Unit,
    /** Forgets the places trips were started to. */
    val clearRecent: () -> Unit,
    /** Forgets where the vehicle was left. */
    val forgetParked: () -> Unit,
    val share: (PlacePin) -> Unit,
    val copy: (PlacePin) -> Unit,
    /** Hands the place to a map or navigation app the driver picks. */
    val openElsewhere: (PlacePin) -> Unit,
    /** Keeps the map on screen on the device, under the name of the place when it is on it. */
    val keepMap: (PlacePin) -> Unit,
    /** Road routes and their stops. */
    val roads: RoadActions = RoadActions(),
)

/** A place with no address, on the map: where it is and what can be done with it. */
@Composable
internal fun ColumnScope.PlacePanel(
    place: PlacePin,
    marks: Map<PlaceMark, String>,
    actions: PlaceActions,
    /** Whether a road route is waiting for stops. */
    takesStops: Boolean = false,
) {
    // Asked for this place: when another one takes the screen, the question goes with it.
    var naming by rememberSaveable(place.point, place.id) { mutableStateOf(false) }
    BackHandler(onBack = actions.close)
    // On a short window or with large type the card scrolls, and the way out stays in view.
    Column(
        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (takesStops) AddStopButton { actions.roads.addStop(place) }
        PlaceCard(place, marks, actions) { naming = true }
    }
    PlaceButton(R.string.close, actions.close)
    if (naming) {
        NameDialog(
            title = stringResource(R.string.place_name),
            current = place.name.orEmpty(),
            onDismiss = { naming = false },
            onSave = { name ->
                actions.save(place, name)
                naming = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceCard(
    place: PlacePin,
    marks: Map<PlaceMark, String>,
    actions: PlaceActions,
    onName: () -> Unit,
) {
    Text(
        text = place.name ?: stringResource(R.string.place),
        style = MaterialTheme.typography.headlineSmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
    )
    SelectionContainer { Text(placeText(place.point), style = MaterialTheme.typography.bodyLarge) }
    Button(onClick = { actions.routeTo(place) }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(stringResource(R.string.place_route), fontSize = 20.sp)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // With no road known: a straight line to the place, for where maps have no roads.
        PlaceButton(R.string.place_go) { actions.headFor(place) }
        PlaceButton(R.string.place_open_elsewhere) { actions.openElsewhere(place) }
        PlaceButton(R.string.share) { actions.share(place) }
        PlaceButton(R.string.place_copy) { actions.copy(place) }
        PlaceButton(R.string.offline_download_area) { actions.keepMap(place) }
        PlaceButton(if (place.id == null) R.string.save else R.string.rename, onName)
        ReportProblemButton(place.point)
        place.id?.let { id ->
            MarkButtons(id, marks, actions.mark)
            PlaceButton(R.string.place_forget) { actions.forget(id) }
        }
    }
}

@Composable
private fun PlaceButton(
    @StringRes label: Int,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(label)) }
}

/** The way to a place from the first screen: type or paste where it is, or pick a saved one. */
@Composable
internal fun PlaceEntry(
    saved: List<PlacePin>,
    recent: List<PlacePin>,
    actions: PlaceActions,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    PlaceButton(R.string.place_find) { asking = true }
    if (asking) PlaceDialog(saved, recent, actions, onDone = { asking = false })
}

@Composable
private fun PlaceDialog(
    saved: List<PlacePin>,
    recent: List<PlacePin>,
    actions: PlaceActions,
    onDone: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var refused by remember { mutableStateOf<PlaceReadException?>(null) }
    var search by remember { mutableStateOf<PlaceSearch?>(null) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val type: (String) -> Unit = { typed ->
        // A text too long is not taken at all: cut, it could read as another place.
        val fits = typed.length <= MAX_PLACE_TEXT
        if (fits) text = typed
        search = null
        refused = if (fits) null else PlaceReadException.NotCoordinates()
    }
    val find: (String) -> Unit = { query ->
        searching = true
        scope.launch {
            search = actions.find(query)
            searching = false
        }
    }
    // What was heard is looked for at once. The driver still picks the place from the list.
    val voice =
        rememberVoiceInput { heard ->
            type(heard)
            if (!searching) find(heard)
        }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.place_find)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PlaceField(text, refused, voice) { typed ->
                    voice?.stop()
                    type(typed)
                }
                voice?.let { VoiceSearchStatus(it) }
                FoundList(search, searching) { found ->
                    actions.showFound(found)
                    onDone()
                }
                KeptPlaces(saved, recent, actions, onDone)
            }
        },
        confirmButton = {
            SearchButton(enabled = !searching && text.isNotBlank()) {
                voice?.stop()
                // Coordinates are read on the device. Anything else is a name to look for.
                if (actions.show(text) == null) onDone() else find(text)
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The saved and the recent places, to go to without typing. */
@Composable
private fun KeptPlaces(
    saved: List<PlacePin>,
    recent: List<PlacePin>,
    actions: PlaceActions,
    onDone: () -> Unit,
) {
    val go: (PlacePin) -> Unit = { place ->
        actions.headFor(place)
        onDone()
    }
    PlaceList(R.string.saved_places, saved, onGo = go) { place ->
        place.id?.let(actions.open)
        onDone()
    }
    // A recent place has no card of its own: the tap shows its point on the map.
    PlaceList(R.string.recent_places, recent, onGo = go) { place ->
        actions.pin(place.point)
        onDone()
    }
    if (recent.isNotEmpty()) PlaceButton(R.string.recent_clear, actions.clearRecent)
}

@Composable
private fun PlaceList(
    @StringRes title: Int,
    places: List<PlacePin>,
    onGo: (PlacePin) -> Unit,
    onOpen: (PlacePin) -> Unit,
) {
    if (places.isEmpty()) return
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp).semantics { heading() },
    )
    for (place in places) {
        val name = place.name ?: placeText(place.point)
        val goTo = stringResource(R.string.place_go_to, name)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.Button) { onOpen(place) }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 12.dp),
            )
            // One tap from the list to a trip, with no card in between.
            TextButton(onClick = { onGo(place) }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = goTo }) {
                Text(stringResource(R.string.place_go))
            }
        }
    }
}

@StringRes
private fun problemText(problem: PlaceReadException): Int =
    when (problem) {
        is PlaceReadException.Empty, is PlaceReadException.NotCoordinates -> R.string.place_error_not
        is PlaceReadException.Ambiguous -> R.string.place_error_ambiguous
        is PlaceReadException.OutOfRange -> R.string.place_error_range
        is PlaceReadException.NeedsPlaceNearby -> R.string.place_error_short_code
    }

/** What the search found, to pick from, or why it found nothing. */
@Composable
internal fun FoundList(
    search: PlaceSearch?,
    searching: Boolean,
    onPick: (FoundPlace) -> Unit,
) {
    val status =
        when {
            searching -> R.string.place_searching
            search is PlaceSearch.Failed -> R.string.error_road_service
            search is PlaceSearch.Found && search.places.isEmpty() -> R.string.place_search_none
            else -> null
        }
    if (status != null) {
        Text(
            stringResource(status),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (searching || search !is PlaceSearch.Found) return
    for (found in search.places) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { onPick(found) }
                .heightIn(min = 56.dp)
                .padding(vertical = 8.dp),
        ) {
            Text(found.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (found.detail.isNotEmpty()) {
                Text(
                    found.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SearchButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(enabled = enabled, onClick = onClick) { Text(stringResource(R.string.place_search)) }
}

@Composable
private fun PlaceField(
    text: String,
    refused: PlaceReadException?,
    voice: VoiceInput?,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        label = { Text(stringResource(R.string.place_hint)) },
        isError = refused != null,
        supportingText = {
            Text(
                text = stringResource(refused?.let(::problemText) ?: R.string.place_example),
                // Why the place was refused is said aloud too, not only shown.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        trailingIcon = voice?.let { { MicButton(it) } },
        maxLines = 3,
        modifier = Modifier.fillMaxWidth(),
    )
}
