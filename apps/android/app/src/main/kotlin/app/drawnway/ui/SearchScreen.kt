package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.LocalMatch
import app.drawnway.MAX_PLACE_TEXT
import app.drawnway.PlaceLookup
import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.askingLocationFirst
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.localMatches
import app.drawnway.markedPlaces
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint
import kotlinx.coroutines.delay

private const val TYPING_PAUSE_MS = 150L
private const val KEPT_SHOWN = 6
private val ROW_HEIGHT = 64.dp

/**
 * Where to go: what the device knows shows while typing, and a service on the network is asked
 * only when the driver taps for it.
 */
@Composable
internal fun SearchScreen(
    state: UiState,
    actions: PlaceActions,
    onOpenRoute: (String) -> Unit,
    onPickOnMap: () -> Unit,
    onDone: () -> Unit,
    /** What is asked for in the empty field. */
    @StringRes hint: Int = R.string.place_hint,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val lookup = remember { PlaceLookup(scope) }
    val context = LocalContext.current
    val keyboard = LocalFocusManager.current
    val here by produceState(context.lastKnownPoint()) { herePoint(context, approximate = true)?.let { value = it } }
    val type: (String) -> Unit = { typed ->
        // A text too long is not taken at all: cut, it could read as another place.
        if (typed.length <= MAX_PLACE_TEXT) text = typed
        lookup.clear()
    }
    val onPickFound: (FoundPlace) -> Unit = { found ->
        actions.showFound(found)
        onDone()
    }
    val find: (String) -> Unit = { wanted ->
        // Coordinates are read on the device. Anything else is a name to look for.
        if (wanted.isNotBlank()) {
            keyboard.clearFocus()
            if (actions.show(wanted) == null) onDone() else lookup.look { actions.find(wanted, here) }
        }
    }
    // What was heard is looked for at once. The driver still picks the place from the list.
    val hear: (String) -> Unit = { heard ->
        type(heard)
        find(heard)
    }
    val voice = rememberVoiceInput(hear)
    BackHandler(onBack = onDone)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 8.dp)) {
            val mic = @Composable { Mic(voice, state.preferences.phoneVoice, actions.allowPhoneVoice, hear) }
            SearchField(text, hint, mic, onDone, onSearch = { find(text) }) {
                voice?.stop()
                type(it)
            }
            voice?.let { VoiceSearchStatus(it) }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                val asked = lookup.searching || lookup.found != null
                if (!asked) {
                    if (text.isBlank()) {
                        MarkChips(state, actions, onDone) {
                            onDone()
                            onPickOnMap()
                        }
                    }
                    KnownMatches(text, state, here, actions, onOpenRoute, onDone)
                    if (text.isBlank()) {
                        if (state.recent.isNotEmpty()) ClearRecent(actions.clearRecent)
                    } else {
                        KeptRegionMatches(text, here, actions.findKept, onPickFound)
                        SearchOnline(text.trim()) { find(text) }
                    }
                }
                FoundList(lookup.found, lookup.searching, onPickFound)
            }
        }
    }
}

@Composable
private fun KnownMatches(
    text: String,
    state: UiState,
    here: Point?,
    actions: PlaceActions,
    onOpenRoute: (String) -> Unit,
    onDone: () -> Unit,
) {
    val matches = remember(text, state.places, state.recent, state.saved, here) { localMatches(text, state, here) }
    LocalMatches(matches, actions.forgetRecent) { match ->
        when (match) {
            is LocalMatch.Kept -> actions.look(match.place)
            is LocalMatch.Route -> onOpenRoute(match.route.id)
        }
        onDone()
    }
}

/** What the regions kept on the device have by the name being typed. */
@Composable
private fun KeptRegionMatches(
    text: String,
    here: Point?,
    find: suspend (String, Point?) -> List<FoundPlace>,
    onPick: (FoundPlace) -> Unit,
) {
    val found by produceState(emptyList<FoundPlace>(), text, here) {
        // A letter typed while the last one is looked for starts again, so only the last is read.
        delay(TYPING_PAUSE_MS)
        value = find(text, here)
    }
    if (found.isEmpty()) return
    SectionTitle(R.string.search_in_regions)
    for (place in found.take(KEPT_SHOWN)) FoundRow(place) { onPick(place) }
}

@Composable
private fun SearchField(
    text: String,
    @StringRes hint: Int,
    mic: @Composable () -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onChange: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    // The keyboard is up when the screen is, and stays down after a rotation with a list to read.
    LaunchedEffect(Unit) { if (text.isEmpty()) focus.requestFocus() }
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        placeholder = { Text(stringResource(hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.close))
            }
        },
        trailingIcon = {
            Row {
                if (text.isNotEmpty()) {
                    IconButton(onClick = { onChange("") }, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.search_clear))
                    }
                }
                mic()
            }
        },
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** Home and work, by road with one tap, and picking the place on the map. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarkChips(
    state: UiState,
    actions: PlaceActions,
    onDone: () -> Unit,
    onPickOnMap: () -> Unit,
) {
    val go = rememberGoTo(state, actions, onDone = onDone)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((mark, place) in markedPlaces(state.places, state.marks)) {
            val icon = if (mark == PlaceMark.Home) R.drawable.ic_home else R.drawable.ic_work
            SearchChip(icon, mark.label()) { go(place) }
        }
        SearchChip(R.drawable.ic_pin, R.string.search_on_map, onPickOnMap)
    }
}

@Composable
private fun SearchChip(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    onClick: () -> Unit,
) {
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(label), style = MaterialTheme.typography.titleSmall) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp)) },
        shape = CircleShape,
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

@Composable
private fun LocalMatches(
    matches: List<LocalMatch>,
    onForget: (PlacePin) -> Unit,
    onPick: (LocalMatch) -> Unit,
) {
    if (matches.isEmpty()) return
    SectionTitle(R.string.search_on_device)
    for (match in matches) {
        when (match) {
            is LocalMatch.Kept -> {
                val icon = if (match.saved) R.drawable.ic_star else R.drawable.ic_recent
                val detail = stringResource(if (match.saved) R.string.search_saved else R.string.search_recent)
                val forget = if (match.saved) null else ({ onForget(match.place) })
                ResultRow(match.name, detail, match.awayM, icon, forget) { onPick(match) }
            }

            is LocalMatch.Route -> {
                val length = rememberDistanceText(match.route.lengthMeters)
                ResultRow(match.name, stringResource(R.string.search_route, length), null, R.drawable.ic_navigation) { onPick(match) }
            }
        }
    }
}

@Composable
private fun SearchOnline(
    text: String,
    onSearch: () -> Unit,
) {
    SectionTitle(R.string.search_online)
    FilledTonalButton(onClick = onSearch, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Icon(painterResource(R.drawable.ic_search), contentDescription = null, modifier = Modifier.padding(end = 8.dp))
        Text(
            stringResource(R.string.search_for, text),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ClearRecent(onClear: () -> Unit) {
    var asked by rememberSaveable { mutableStateOf(false) }
    if (asked) {
        SureDialog(R.string.privacy_clear_recent_title, R.string.recent_clear, onSure = onClear) { asked = false }
    }
    TextButton(onClick = { asked = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.recent_clear)) }
}

@Composable
private fun SectionTitle(
    @StringRes title: Int,
) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
    )
}

/** A place or a route to pick: what it is called, where it is and how far. */
@Composable
internal fun ResultRow(
    name: String,
    detail: String,
    awayM: Double?,
    @DrawableRes icon: Int,
    /** Takes it off the list, for one that can go. */
    onForget: (() -> Unit)? = null,
    /** What has to be read before it is picked: never cut, however long the rest is. */
    note: String = "",
    /** What else can be done with it, ahead of the way to forget it. */
    end: @Composable () -> Unit = {},
    onPick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onPick)
                .heightIn(min = ROW_HEIGHT)
                .padding(vertical = 8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (note.isNotEmpty()) {
                Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        awayM?.let { Text(rememberDistanceText(it), style = MaterialTheme.typography.titleSmall) }
        end()
        if (onForget != null) {
            IconButton(onClick = onForget, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.stop_remove, name))
            }
        }
    }
}
