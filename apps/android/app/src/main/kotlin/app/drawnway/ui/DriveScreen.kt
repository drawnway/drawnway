package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BuildConfig
import app.drawnway.LoadedRoute
import app.drawnway.Phase
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.DriveState
import app.drawnway.deviceCountry
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The whole screen: the map with the turn banner over it, and the panel under it.
 *
 * [state] changes when the trip, the route or a setting does. The position that changes every
 * second is [drive], read only by the few small composables that show it, so the screen
 * itself is not redrawn once per fix.
 */
@Composable
fun DriveScreen(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenRoute: () -> Unit,
    library: LibraryActions,
    menu: MenuActions,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val units = state.preferences.unitsIn(deviceCountry())
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    CompositionLocalProvider(LocalUnits provides units) {
        ModalNavigationDrawer(
            drawerState = drawer,
            // A swipe on the map moves the map. The menu opens from its button and closes by a swipe.
            gesturesEnabled = drawer.isOpen,
            drawerContent = { Menu(state.preferences, units, menu) },
            modifier = modifier,
        ) {
            Content(
                state = state,
                drive = drive,
                onOpenMenu = { scope.launch { drawer.open() } },
                panel = PanelActions(onOpenRoute, library, menu, onStart, onStop),
            )
        }
    }
}

/** What the panel under the map can ask for. One value, so it is passed down whole. */
private class PanelActions(
    val openRoute: () -> Unit,
    val library: LibraryActions,
    val menu: MenuActions,
    val start: () -> Unit,
    val stop: () -> Unit,
)

@Composable
private fun Content(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenMenu: () -> Unit,
    panel: PanelActions,
) {
    val styleUrl = if (isSystemInDarkTheme()) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    val topInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    // The panel sits under the map, not over it, so the map credits stay readable and a route
    // fitted to the map is never hidden behind the panel.
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            MapPane(
                styleUrl = styleUrl,
                line = state.route?.line.orEmpty(),
                lengthMeters = state.route?.lengthMeters ?: 0.0,
                drive = drive,
                shape = state.preferences.shape,
                color = state.preferences.color,
                modifier = Modifier.fillMaxSize(),
            )
            if (state.phase == Phase.Driving) {
                DriveBanner(drive, Modifier.align(Alignment.TopCenter).windowInsetsPadding(topInsets).padding(12.dp))
            } else {
                // While driving the banner owns the top edge, and the menu is not for a moving car.
                MenuButton(onOpenMenu, Modifier.align(Alignment.TopStart).windowInsetsPadding(topInsets).padding(12.dp))
            }
        }
        Panel(state, drive, panel)
    }
}

/**
 * Reads the position and hands the banner its values, formatting the distance only when what
 * it shows changes. This is the one place the banner is exposed to every fix.
 */
@Composable
private fun DriveBanner(
    drive: StateFlow<DriveState?>,
    modifier: Modifier = Modifier,
) {
    val current = drive.collectAsStateWithLifecycle().value
    val next = current?.next ?: return
    val distanceText = rememberDistanceText(next.distanceM)
    TurnBanner(
        sign = next.sign,
        distanceText = distanceText,
        street = next.street,
        offRoute = current.offRoute,
        modifier = modifier,
    )
}

/** What the list of saved routes can ask for. One value, so the screen passes it down whole. */
class LibraryActions(
    val open: (String) -> Unit,
    /** Opens a route to be driven from its end to its start. */
    val openReversed: (String) -> Unit,
    /** Hands the route's file to another app. */
    val share: (String) -> Unit,
    val rename: (String, String) -> Unit,
    val delete: (String) -> Unit,
    val close: () -> Unit,
)

/** The text of [meters], written again only when the rounded distance changes. */
@Composable
internal fun rememberDistanceText(meters: Double): String {
    val shown = shownDistance(meters, LocalUnits.current)
    val locale = LocalResources.current.configuration.locales[0]
    return remember(shown, locale) { formatShown(shown, locale) }
}

/** "1.5 km left" for [meters], written again only when the rounded distance changes. */
@Composable
private fun rememberRemainingText(meters: Double): String {
    val shown = shownDistance(meters, LocalUnits.current)
    val locale = LocalResources.current.configuration.locales[0]
    val resources = LocalResources.current
    return remember(shown, locale, resources) {
        resources.getString(R.string.remaining, formatShown(shown, locale))
    }
}

@Composable
private fun Panel(
    state: UiState,
    drive: StateFlow<DriveState?>,
    actions: PanelActions,
    modifier: Modifier = Modifier,
) {
    val library = actions.library
    Surface(shadowElevation = 8.dp, modifier = modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            val route = state.route
            when (state.phase) {
                Phase.Idle -> {
                    if (state.saved.isNotEmpty()) {
                        // The buttons below are measured first: on a short window the list
                        // gets what is left, never the room of the buttons.
                        SavedRoutes(state.saved, library, Modifier.weight(1f, fill = false))
                    }
                    PrimaryButton(stringResource(R.string.open_route), actions.openRoute)
                }

                Phase.Loading -> {
                    Text(stringResource(R.string.loading_route), style = MaterialTheme.typography.titleMedium)
                }

                Phase.Ready -> {
                    if (route != null) {
                        RouteSummary(route, rememberDistanceText(route.lengthMeters))
                    }
                    PrimaryButton(stringResource(R.string.start), actions.start)
                    TextButton(onClick = library.close, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.choose_another))
                    }
                }

                Phase.Driving -> {
                    DrivingPanel(drive, state.preferences.muted, actions)
                }

                Phase.Arrived -> {
                    Text(stringResource(R.string.arrived), style = MaterialTheme.typography.headlineSmall)
                    PrimaryButton(stringResource(R.string.choose_another), library.close)
                }
            }
            val message = statusText(state)
            if (message != null) {
                Text(
                    text = message,
                    color = if (state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (state.problem == null && state.voiceMissing) {
                TextButton(onClick = actions.menu.installVoice, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.install_voice))
                }
            }
        }
    }
}

/** The one line under the buttons: what went wrong, or that the voice is missing. */
@Composable
private fun statusText(state: UiState): String? {
    val text =
        when (state.problem) {
            Problem.BadFile -> R.string.error_bad_file
            Problem.FileTooLarge -> R.string.error_file_too_large
            Problem.FileCompressed -> R.string.error_file_compressed
            Problem.FileWithoutLine -> R.string.error_file_no_line
            Problem.FileBadPoint -> R.string.error_file_bad_point
            Problem.FileTooLong -> R.string.error_file_too_long
            Problem.NoLocation -> R.string.error_no_gps_permission
            Problem.NoGps -> R.string.error_no_gps
            Problem.LocationOff -> R.string.location_disabled
            Problem.NavigationStart -> R.string.error_navigation_start
            Problem.NameTaken -> R.string.error_name_taken
            Problem.Library -> R.string.error_library
            Problem.RouteNotKept -> R.string.error_route_not_kept
            Problem.Other -> R.string.error_generic
            null -> if (state.voiceMissing) R.string.speech_unavailable else null
        }
    return text?.let { stringResource(it) }
}

/** Reads the position and passes on the remaining distance as text: null until the first fix. */
@Composable
private fun DrivingPanel(
    drive: StateFlow<DriveState?>,
    muted: Boolean,
    actions: PanelActions,
) {
    val current = drive.collectAsStateWithLifecycle().value
    val remaining = current?.let { rememberRemainingText(it.remainingM) }
    val change = actions.menu.change
    DrivingControls(remaining, muted, onMute = { change { it.copy(muted = !it.muted) } }, onStop = actions.stop)
}

@Composable
private fun DrivingControls(
    remainingText: String?,
    muted: Boolean,
    onMute: () -> Unit,
    onStop: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = remainingText ?: stringResource(R.string.waiting_for_gps),
            fontSize = 22.sp,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        // One tap silences the voice and one brings it back, with no menu to open while moving.
        FilledTonalIconButton(onClick = onMute, modifier = Modifier.size(56.dp)) {
            Icon(
                painterResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on),
                contentDescription = stringResource(if (muted) R.string.unmute else R.string.mute),
            )
        }
    }
    OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Text(stringResource(R.string.stop), fontSize = 18.sp)
    }
}

@Composable
private fun RouteSummary(
    route: LoadedRoute,
    length: String,
) {
    val turns = pluralStringResource(R.plurals.turns, route.turns, route.turns)
    val reversed = if (route.reversed) " · ${stringResource(R.string.reversed)}" else ""
    Column {
        if (route.name != null) {
            Text(route.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(
            "$length · $turns$reversed",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(label, fontSize = 20.sp)
    }
}
