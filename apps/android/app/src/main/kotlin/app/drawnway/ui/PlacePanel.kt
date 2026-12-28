package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.PlaceSearch
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.askingLocationFirst
import app.drawnway.core.FoundPlace
import app.drawnway.core.PlaceReadException
import app.drawnway.core.Point
import app.drawnway.placeText

/** What the screen can do with a place. One value, so it is passed down whole. */
class PlaceActions(
    /** Shows the place a text names. Answers why not, or null when it is on screen. */
    val show: (String) -> PlaceReadException?,
    /** Shows the point pressed on the map. */
    val pin: (Point) -> Unit,
    /** Looks for places by what they are called. Asks a service on the network. */
    val find: suspend (text: String, here: Point?) -> PlaceSearch,
    /** Looks in the regions kept on the device, at no cost to anyone. */
    val findKept: suspend (text: String, here: Point?) -> List<FoundPlace>,
    /** Shows a place the search found. */
    val showFound: (FoundPlace) -> Unit,
    /** Asks for the way to the place along the roads and opens it as a route. */
    val routeTo: (PlacePin) -> Unit,
    /** Shows a saved place, by its id. */
    val open: (String) -> Unit,
    /** Shows a place the device keeps, saved or driven to. */
    val look: (PlacePin) -> Unit,
    /** The address of a place, when the driver allows lookups and the service knows one. */
    val addressOf: suspend (Point) -> String?,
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
    /** Forgets one of them. */
    val forgetRecent: (PlacePin) -> Unit,
    /** Forgets where the vehicle was left. */
    val forgetParked: () -> Unit,
    /** Answers whether the vehicle stays where the trip was stopped. */
    val parkHere: (Boolean) -> Unit = {},
    val share: (PlacePin) -> Unit,
    val copy: (PlacePin) -> Unit,
    /** Hands the place to a map or navigation app the driver picks. */
    val openElsewhere: (PlacePin) -> Unit,
    /** Keeps the map on screen on the device, under the name of the place when it is on it. */
    val keepMap: (PlacePin) -> Unit,
    /** Lets the voice service of the phone hear a search, from now on. */
    val allowPhoneVoice: () -> Unit,
    /** Road routes and their stops. */
    val roads: RoadActions = RoadActions(),
    /** The place a text gives the coordinates of. */
    val read: (String) -> PlacePin = { throw PlaceReadException.NotCoordinates() },
    /** Saves a place as home or work, in the stead of the one there was. */
    val keepAs: (PlaceMark, PlacePin) -> Unit = { _, _ -> },
    /** Forgets the trips made to a place. */
    val forgetFrequent: (PlacePin) -> Unit = {},
)

/** A place with no address, on the map: where it is and what can be done with it. */
@Composable
internal fun ColumnScope.PlacePanel(
    place: PlacePin,
    marks: Map<PlaceMark, String>,
    actions: PlaceActions,
    /** Whether a road route is waiting for stops. */
    takesStops: Boolean = false,
    /** Whether a route is being worked out. */
    finding: Boolean = false,
    /** The opening hours, as the map writes them. */
    hours: String? = null,
) {
    // Asked for this place: when another one takes the screen, the question goes with it.
    var naming by rememberSaveable(place.point, place.id) { mutableStateOf(false) }
    BackHandler(onBack = actions.close)
    // On a short window or with large type the card scrolls, and the way out stays in view.
    Column(
        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (takesStops) RouteButton(stringResource(R.string.stop_add_here), finding) { actions.roads.addStop(place) }
        PlaceCard(place, marks, actions, finding.takeUnless { takesStops }, hours) { naming = true }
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
    /** Whether a route is being worked out. Null when a trip waits for stops: a route to here would throw it away. */
    finding: Boolean?,
    hours: String?,
    onName: () -> Unit,
) {
    Text(
        text = place.name ?: stringResource(R.string.place),
        style = MaterialTheme.typography.headlineSmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
    )
    if (place.approximate) Text(stringResource(R.string.place_approximate), style = MaterialTheme.typography.bodyMedium)
    OpenNowRow(hours)
    // Of this place alone: the address of the one before is never shown beside these coordinates.
    val address by key(place.point) { produceState<String?>(null) { value = actions.addressOf(place.point) } }
    SelectionContainer {
        Column {
            address?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            Text(placeText(place.point), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val routeTo = askingLocationFirst { actions.routeTo(place) }
    if (finding != null) RouteButton(stringResource(R.string.place_route), finding, routeTo)
    var more by rememberSaveable(place.point, place.id) { mutableStateOf(false) }
    val links = LocalUriHandler.current
    val context = LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlaceButton(if (place.id == null) R.string.save else R.string.rename, onName)
        PlaceButton(R.string.share) { actions.share(place) }
        PlaceButton(R.string.place_google_maps) { links.openOrSay(googleMapsAt(place.point), context) }
        PlaceButton(R.string.place_street_view) { links.openOrSay(streetViewAt(place.point), context) }
        if (!more) PlaceButton(R.string.place_more) { more = true }
    }
    if (more) MorePlaceButtons(place, marks, actions, leaves = finding != null)
}

/** What is done with a place less often, out of the way until asked for. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MorePlaceButtons(
    place: PlacePin,
    marks: Map<PlaceMark, String>,
    actions: PlaceActions,
    /** Whether a trip straight to the place may take the stead of what is on the screen. */
    leaves: Boolean,
) {
    var removing by rememberSaveable(place.id) { mutableStateOf(false) }
    if (removing) RemovePlaceDialog(place, actions.forget) { removing = false }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // With no road known: a straight line to the place, for where maps have no roads.
        if (leaves) PlaceButton(R.string.place_go) { actions.headFor(place) }
        PlaceButton(R.string.place_open_elsewhere) { actions.openElsewhere(place) }
        PlaceButton(R.string.place_copy) { actions.copy(place) }
        PlaceButton(R.string.offline_download_area) { actions.keepMap(place) }
        ReportProblemButton(place.point)
        RefuseHereButtons(place.point, place.name)
        place.id?.let { id ->
            MarkButtons(id, marks, actions.mark)
            PlaceButton(R.string.place_forget) { removing = true }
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

/** What the search found, to pick from, or why it found nothing. */
@Composable
internal fun FoundList(
    search: PlaceSearch?,
    searching: Boolean,
    onPick: (FoundPlace) -> Unit,
) {
    if (searching) return Working(stringResource(R.string.place_searching))
    val status =
        when {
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
    if (search !is PlaceSearch.Found) return
    for (found in search.places) FoundRow(found) { onPick(found) }
}

/** A place found. One that is only about there says so, for the driver to look before setting off. */
@Composable
internal fun FoundRow(
    found: FoundPlace,
    onPick: () -> Unit,
) {
    val note = if (found.approximate) stringResource(R.string.place_approximate) else ""
    ResultRow(found.name, found.detail, found.awayM, R.drawable.ic_pin, note = note, onPick = onPick)
}
