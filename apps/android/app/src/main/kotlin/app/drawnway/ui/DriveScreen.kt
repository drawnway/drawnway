package app.drawnway.ui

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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.AppLanguage
import app.drawnway.BuildConfig
import app.drawnway.Phase
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape
import app.drawnway.core.DriveState
import kotlinx.coroutines.flow.StateFlow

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
    onStart: () -> Unit,
    onStop: () -> Unit,
    onChooseLanguage: (AppLanguage?) -> Unit,
    onChooseShape: (VehicleShape) -> Unit,
    onChooseColor: (VehicleColor) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val styleUrl = if (isSystemInDarkTheme()) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    // The panel sits under the map, not over it, so the map credits stay readable and a route
    // fitted to the map is never hidden behind the panel.
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            MapPane(
                styleUrl = styleUrl,
                line = state.route?.line.orEmpty(),
                drive = drive,
                shape = state.preferences.shape,
                color = state.preferences.color,
                modifier = Modifier.fillMaxSize(),
            )
            if (state.phase == Phase.Driving) {
                DriveBanner(
                    drive = drive,
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                            ).padding(12.dp),
                )
            }
        }
        Panel(
            state = state,
            drive = drive,
            onOpenRoute = onOpenRoute,
            library = library,
            onStart = onStart,
            onStop = onStop,
            onOpenSettings = { showSettings = true },
        )
    }
    if (showSettings) {
        SettingsSheet(
            preferences = state.preferences,
            onChooseLanguage = onChooseLanguage,
            onChooseShape = onChooseShape,
            onChooseColor = onChooseColor,
            onDismiss = { showSettings = false },
        )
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
    val rename: (String, String) -> Unit,
    val delete: (String) -> Unit,
    val close: () -> Unit,
)

/** The text of [meters], written again only when the rounded distance changes. */
@Composable
internal fun rememberDistanceText(meters: Double): String {
    val rounded = roundDistance(meters)
    val locale = LocalResources.current.configuration.locales[0]
    return remember(rounded, locale) { formatRounded(rounded, locale) }
}

/** "1.5 km left" for [meters], written again only when the rounded distance changes. */
@Composable
private fun rememberRemainingText(meters: Double): String {
    val rounded = roundDistance(meters)
    val locale = LocalResources.current.configuration.locales[0]
    val resources = LocalResources.current
    return remember(rounded, locale, resources) {
        resources.getString(R.string.remaining, formatRounded(rounded, locale))
    }
}

@Composable
private fun Panel(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenRoute: () -> Unit,
    library: LibraryActions,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                        SavedRoutes(
                            state.saved,
                            library.open,
                            library.rename,
                            library.delete,
                            Modifier.weight(1f, fill = false),
                        )
                    }
                    PrimaryButton(stringResource(R.string.open_route), onOpenRoute)
                    SettingsButton(onOpenSettings)
                }

                Phase.Loading -> {
                    Text(stringResource(R.string.loading_route), style = MaterialTheme.typography.titleMedium)
                }

                Phase.Ready -> {
                    if (route != null) {
                        RouteSummary(route.name, rememberDistanceText(route.lengthMeters), route.turns)
                    }
                    PrimaryButton(stringResource(R.string.start), onStart)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = library.close, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.choose_another))
                        }
                        SettingsButton(onOpenSettings)
                    }
                }

                Phase.Driving -> {
                    DrivingPanel(drive, onStop)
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
    onStop: () -> Unit,
) {
    val current = drive.collectAsStateWithLifecycle().value
    val remaining = current?.let { rememberRemainingText(it.remainingM) }
    DrivingControls(remaining, onStop)
}

@Composable
private fun DrivingControls(
    remainingText: String?,
    onStop: () -> Unit,
) {
    Text(
        text = remainingText ?: stringResource(R.string.waiting_for_gps),
        fontSize = 22.sp,
        style = MaterialTheme.typography.titleLarge,
    )
    OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Text(stringResource(R.string.stop), fontSize = 18.sp)
    }
}

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.settings))
    }
}

@Composable
private fun RouteSummary(
    name: String?,
    length: String,
    turns: Int,
) {
    Column {
        if (name != null) {
            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(
            "$length · ${pluralStringResource(R.plurals.turns, turns, turns)}",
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
