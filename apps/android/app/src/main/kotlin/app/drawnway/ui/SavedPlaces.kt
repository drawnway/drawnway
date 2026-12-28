package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.Phase
import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.PlaceSlot
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.favorites
import app.drawnway.markedPlaces
import app.drawnway.metersApart
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint
import app.drawnway.placeText
import kotlinx.coroutines.launch

private val BADGE_PLACES = Color(0xFFB7791F)

/** What the menu knows of the page of saved places. */
internal class SavedPlacesHandle(
    val count: Int = 0,
    val open: () -> Unit = {},
)

internal val LocalSavedPlaces = compositionLocalOf { SavedPlacesHandle() }

/** Opens the page as the menu gets out of its way. */
@Composable
internal fun savedPlacesHandle(
    count: Int,
    shown: MutableState<Boolean>,
    menu: DrawerState,
): SavedPlacesHandle {
    val scope = rememberCoroutineScope()
    return SavedPlacesHandle(count) {
        scope.launch { menu.close() }
        shown.value = true
    }
}

/** The way into the page from the menu, with how many places are saved. */
@Composable
internal fun SavedPlacesRow() {
    val saved = LocalSavedPlaces.current
    val wholeScreen = LocalWholeScreen.current
    val count = saved.count.takeIf { it > 0 }?.toString()
    val name = stringResource(R.string.saved_places)
    BadgeRow(name, R.drawable.ic_star, BADGE_PLACES, count, Modifier.sought(name)) { wholeScreen(saved.open) }
}

/** What the page of saved places asks for. */
@Stable
internal class SavedPlacesActions(
    val go: (PlacePin) -> Unit,
    /** Shows one on the map, with its card. */
    val look: (PlacePin) -> Unit,
    /** Opens the search for a place to put in a slot. */
    val searchFor: (PlaceSlot) -> Unit,
    val close: () -> Unit,
)

/** The page over the map. A route that is open closes only when something asked for here takes its place. */
@Composable
internal fun SavedPlacesHost(
    shown: Boolean,
    state: UiState,
    panel: PanelActions,
    onClose: () -> Unit,
) {
    // Outside the page: the question about the location can outlive it.
    val clearMap = { if (state.phase != Phase.Idle) panel.library.close() }
    val start = rememberGoTo(state, panel.places, makeRoom = clearMap)
    OverScreen(shown) {
        val actions =
            SavedPlacesActions(
                go = { place ->
                    onClose()
                    start(place)
                },
                look = { place ->
                    onClose()
                    clearMap()
                    panel.places.look(place)
                },
                searchFor = panel.searchFor,
                close = onClose,
            )
        SavedPlacesPage(state, panel.places, actions)
    }
}

/** Home and work, the favorites and the places gone to often: to go there, or to put them in order. */
@Composable
private fun SavedPlacesPage(
    state: UiState,
    places: PlaceActions,
    actions: SavedPlacesActions,
) {
    val context = LocalContext.current
    val here by produceState(context.lastKnownPoint()) { herePoint(context, approximate = true)?.let { value = it } }
    val marked = remember(state.places, state.marks) { markedPlaces(state.places, state.marks).toMap() }
    val others = remember(state.places, state.marks) { favorites(state.places, state.marks) }
    var renaming by remember { mutableStateOf<PlacePin?>(null) }
    var removing by remember { mutableStateOf<PlacePin?>(null) }
    val remove = { place: PlacePin -> removing = place }
    val away = { place: PlacePin -> here?.let { metersApart(it, place.point) } }
    BackHandler(onBack = actions.close)
    DarkTopHere()
    Surface(Modifier.fillMaxSize()) {
        Column {
            RefusedBar(stringResource(R.string.saved_places), actions.close)
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(vertical = 8.dp),
            ) {
                for (slot in listOf(PlaceSlot.Home, PlaceSlot.Work)) {
                    slot.mark?.let { mark -> MarkedRow(mark, marked[mark], away, remove, actions) { actions.searchFor(slot) } }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (others.isEmpty()) {
                    Text(
                        stringResource(R.string.saved_places_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                for (place in others) {
                    val choices = listOf(R.string.rename to { renaming = place }) + markChoices(place, places)
                    val name = place.name ?: placeText(place.point)
                    SavedRow(R.drawable.ic_star, name, null, away(place), choices + placeChoices(place, remove, actions)) {
                        actions.go(place)
                    }
                }
                FilledTonalButton(
                    onClick = { actions.searchFor(PlaceSlot.Favorite) },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                    Text(stringResource(R.string.place_add), style = MaterialTheme.typography.titleMedium)
                }
                Box(Modifier.padding(horizontal = 20.dp)) { FrequentPlaces(state, places, actions.go) { name, go -> GoButton(name, go) } }
            }
        }
    }
    removing?.let { place -> RemovePlaceDialog(place, places.forget) { removing = null } }
    renaming?.let { place ->
        NameDialog(stringResource(R.string.place_name), place.name.orEmpty(), onDismiss = { renaming = null }) { name ->
            places.save(place, name)
            renaming = null
        }
    }
}

/** Home or work: where it is, or the offer to set it. */
@Composable
private fun MarkedRow(
    mark: PlaceMark,
    place: PlacePin?,
    away: (PlacePin) -> Double?,
    remove: (PlacePin) -> Unit,
    actions: SavedPlacesActions,
    onChange: () -> Unit,
) {
    val icon = if (mark == PlaceMark.Home) R.drawable.ic_home else R.drawable.ic_work
    val label = stringResource(mark.label())
    if (place == null) {
        SavedRow(icon, label, stringResource(R.string.place_set), null, emptyList(), onChange)
        return
    }
    val change = listOf<Choice>(R.string.place_change to onChange)
    // A point picked on the map is only called home, which the row says already.
    SavedRow(icon, label, place.name?.takeIf { it != label }, away(place), change + placeChoices(place, remove, actions)) {
        actions.go(place)
    }
}

private typealias Choice = Pair<Int, () -> Unit>

/** What can be done with any saved place. */
private fun placeChoices(
    place: PlacePin,
    remove: (PlacePin) -> Unit,
    actions: SavedPlacesActions,
): List<Choice> =
    listOf(
        R.string.place_on_map to { actions.look(place) },
        R.string.place_forget to { remove(place) },
    )

/** Making a favorite home or work. */
private fun markChoices(
    place: PlacePin,
    places: PlaceActions,
): List<Choice> = PlaceMark.entries.map { mark -> mark.setLabel() to { places.mark(mark, place.id) } }

/** A saved place: a tap on it or on its button goes there, and the one at its end has the rest. */
@Composable
private fun SavedRow(
    @DrawableRes icon: Int,
    name: String,
    detail: String?,
    awayM: Double?,
    choices: List<Choice>,
    onClick: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 64.dp)
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            awayM?.let { Text(rememberDistanceText(it), style = MaterialTheme.typography.bodyMedium, color = quiet) }
        }
        // With no choices there is no place yet: the row only offers to set one.
        if (choices.isNotEmpty()) {
            GoButton(name, onClick)
            MoreButton(name, choices)
        }
    }
}

/** Says that the place is one tap away, and is that tap. */
@Composable
private fun GoButton(
    name: String,
    onClick: () -> Unit,
) {
    val spoken = stringResource(R.string.place_drive_to, name)
    FilledTonalButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken },
    ) {
        Icon(painterResource(R.drawable.ic_navigation), contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.place_drive), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun MoreButton(
    name: String,
    choices: List<Choice>,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.place_more_of, name))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((text, action) in choices) {
                DropdownMenuItem(
                    text = { Text(stringResource(text)) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
        }
    }
}
