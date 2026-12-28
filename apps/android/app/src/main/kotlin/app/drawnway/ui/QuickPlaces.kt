package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.PlaceSlot
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.askingLocationFirst
import app.drawnway.core.Point
import app.drawnway.favorites
import app.drawnway.frequentPlaces
import app.drawnway.markedPlaces
import app.drawnway.picking
import app.drawnway.placeText
import app.drawnway.savedAt

private val CHIP_HEIGHT = 48.dp
private val CHIP_MAX_WIDTH = 200.dp

private val PinSaver =
    listSaver<PlacePin?, Any?>(
        save = { pin -> pin?.let { listOf(it.point.lat, it.point.lng, it.name, it.id) }.orEmpty() },
        restore = { (lat, lng, name, id) -> PlacePin(Point(lat as Double, lng as Double), name as String?, id as String?) },
    )

/** Goes to a place in one tap: the ways there are worked out at once. */
@Composable
internal fun rememberGoTo(
    state: UiState,
    actions: PlaceActions,
    /** Makes room for the place, once it is sure to be shown: the question about the location can be left. */
    makeRoom: () -> Unit = {},
    onDone: () -> Unit = {},
): (PlacePin) -> Unit {
    // Kept with the question about the location, which may outlive the screen.
    var wanted by rememberSaveable(stateSaver = PinSaver) { mutableStateOf<PlacePin?>(null) }
    val go =
        askingLocationFirst {
            wanted?.let { place ->
                makeRoom()
                // Its card stays under the search for a way, and is there when none is found.
                actions.look(place)
                if (!state.plan.adding) actions.routeTo(place)
                onDone()
            }
        }
    return { place ->
        wanted = place
        go()
    }
}

/** Home, work and the favorites, each one tap away, and one more to add. */
@Composable
internal fun QuickPlaces(
    state: UiState,
    actions: PlaceActions,
    onSearchFor: (PlaceSlot) -> Unit,
) {
    val go = rememberGoTo(state, actions)
    val marked = remember(state.places, state.marks) { markedPlaces(state.places, state.marks).toMap() }
    val others = remember(state.places, state.marks) { favorites(state.places, state.marks) }
    var renaming by remember { mutableStateOf<PlacePin?>(null) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        items(listOf(PlaceSlot.Home, PlaceSlot.Work)) { slot ->
            val mark = slot.mark ?: return@items
            val place = marked[mark]
            val icon = if (mark == PlaceMark.Home) R.drawable.ic_home else R.drawable.ic_work
            val change = R.string.place_change to { onSearchFor(slot) }
            QuickPlace(icon, stringResource(mark.label()), place, actions.forget, change) {
                if (place == null) onSearchFor(slot) else go(place)
            }
        }
        items(others, key = { it.id.orEmpty() }) { place ->
            val rename = R.string.rename to { renaming = place }
            QuickPlace(R.drawable.ic_star, place.name ?: placeText(place.point), place, actions.forget, rename) { go(place) }
        }
        item { QuickPlace(R.drawable.ic_add, stringResource(R.string.place_new), null, {}, null) { onSearchFor(PlaceSlot.Favorite) } }
    }
    renaming?.let { place ->
        NameDialog(stringResource(R.string.place_name), place.name.orEmpty(), onDismiss = { renaming = null }) { name ->
            actions.save(place, name)
            renaming = null
        }
    }
}

/** One of the row. Held, the one with a [place] can be changed or taken away. With none it is only an outline. */
@Composable
private fun QuickPlace(
    @DrawableRes icon: Int,
    label: String,
    place: PlacePin?,
    onForget: (String) -> Unit,
    change: Pair<Int, () -> Unit>?,
    onClick: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    if (removing && place != null) RemovePlaceDialog(place, onForget) { removing = false }
    val colors = MaterialTheme.colorScheme
    Box {
        Surface(
            shape = CircleShape,
            color = if (place == null) Color.Transparent else colors.secondaryContainer,
            contentColor = if (place == null) colors.onSurface else colors.onSecondaryContainer,
            border = if (place == null) BorderStroke(1.dp, colors.outline) else null,
            modifier =
                Modifier.clip(CircleShape).combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = stringResource(R.string.place_more).takeIf { place != null },
                    onLongClick = { open = true }.takeIf { place != null },
                    onClick = onClick,
                ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.heightIn(min = CHIP_HEIGHT).widthIn(max = CHIP_MAX_WIDTH).padding(horizontal = 16.dp),
            ) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
                Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val item = @Composable { text: Int, action: () -> Unit ->
                DropdownMenuItem(
                    text = { Text(stringResource(text)) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
            change?.let { (text, action) -> item(text, action) }
            item(R.string.place_forget) { removing = true }
        }
    }
}

/** The places many trips went to, one tap from another. */
@Composable
internal fun FrequentPlaces(
    state: UiState,
    actions: PlaceActions,
    go: (PlacePin) -> Unit = rememberGoTo(state, actions),
    /** The button that goes to the one of that name, where a list of rows does not say it. */
    goButton: @Composable (name: String, go: () -> Unit) -> Unit = { _, _ -> },
) {
    val places =
        remember(state.tripStarts, state.places, state.preferences.learnTrips) {
            if (state.preferences.learnTrips) state.tripStarts.frequentPlaces(state.places) else emptyList()
        }
    if (places.isEmpty()) return
    Column {
        Text(
            stringResource(R.string.frequent_places),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        for ((place, trips) in places) {
            val count = pluralStringResource(R.plurals.frequent_trips, trips, trips)
            val name = place.name ?: placeText(place.point)
            ResultRow(name, count, null, R.drawable.ic_recent, { actions.forgetFrequent(place) }, end = { goButton(name) { go(place) } }) {
                go(place)
            }
        }
    }
}

/** The search for the place that is to be home, work or a favorite. Nothing is driven to from it. */
@Composable
internal fun SlotSearch(
    slot: PlaceSlot,
    state: UiState,
    actions: PlaceActions,
    picking: PickOnMap,
    onDone: () -> Unit,
) {
    val keep = rememberKeep(slot, state, actions, picking)
    val search = remember(actions, keep) { actions.picking(actions.read, keep) }
    // Home and work are no answer to where they are.
    val offered = state.copy(saved = emptyList(), marks = emptyMap())
    SearchScreen(offered, search, onOpenRoute = {}, onPickOnMap = { picking.start(slot) }, onDone = onDone, hint = slot.question())
}

/** Puts a place in the slot. A favorite is asked its name first. */
@Composable
private fun rememberKeep(
    slot: PlaceSlot,
    state: UiState,
    actions: PlaceActions,
    picking: PickOnMap,
): (PlacePin) -> Unit {
    // A point of the map has no name of its own: home is then called home.
    val label = slot.mark?.let { stringResource(it.label()) }
    return remember(slot, state.places, actions, label) {
        { place ->
            val mark = slot.mark
            if (mark == null) {
                picking.toName = savedAt(state.places, place.point) ?: place
            } else {
                actions.keepAs(mark, place.copy(name = place.name ?: label))
            }
        }
    }
}

/** What a point picked on the map becomes: shown, or put in the slot it was picked for. */
@Composable
internal fun rememberPicked(
    picking: PickOnMap,
    state: UiState,
    actions: PlaceActions,
): (Point) -> Unit {
    val slot = picking.slot ?: return actions.pin
    val keep = rememberKeep(slot, state, actions, picking)
    return { point -> keep(PlacePin(point)) }
}

/** Asks what a new favorite is called. */
@Composable
internal fun FavoriteName(
    picking: PickOnMap,
    onSave: (PlacePin, String) -> Unit,
) {
    val place = picking.toName ?: return
    NameDialog(stringResource(R.string.place_name), place.name.orEmpty(), onDismiss = { picking.toName = null }) { name ->
        onSave(place, name)
        picking.toName = null
    }
}

@StringRes
private fun PlaceSlot.question(): Int =
    when (this) {
        PlaceSlot.Home -> R.string.place_where_home
        PlaceSlot.Work -> R.string.place_where_work
        PlaceSlot.Favorite -> R.string.place_where_new
    }
