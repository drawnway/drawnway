package app.drawnway.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.AppLanguage
import app.drawnway.BuildConfig
import app.drawnway.Phase
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape

@Composable
fun DriveScreen(
    state: UiState,
    onOpenRoute: () -> Unit,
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
                drive = state.drive.takeIf { state.phase == Phase.Driving },
                shape = state.preferences.shape,
                color = state.preferences.color,
                modifier = Modifier.fillMaxSize(),
            )
            val next = state.drive?.next
            if (state.phase == Phase.Driving && next != null) {
                TurnBanner(
                    next = next,
                    offRoute = state.drive.offRoute,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(12.dp),
                )
            }
        }
        Panel(
            state = state,
            onOpenRoute = onOpenRoute,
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

@Composable
private fun Panel(
    state: UiState,
    onOpenRoute: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(shadowElevation = 8.dp, modifier = modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            val route = state.route
            when (state.phase) {
                Phase.Idle -> {
                    PrimaryButton(stringResource(R.string.open_route), onOpenRoute)
                    SettingsButton(onOpenSettings)
                }
                Phase.Loading -> Text(stringResource(R.string.loading_route), style = MaterialTheme.typography.titleMedium)
                Phase.Ready -> {
                    if (route != null) {
                        RouteSummary(route.name, formatDistance(route.lengthMeters), route.turns)
                    }
                    PrimaryButton(stringResource(R.string.start), onStart)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onOpenRoute, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.choose_another))
                        }
                        SettingsButton(onOpenSettings)
                    }
                }
                Phase.Driving -> {
                    val drive = state.drive
                    Text(
                        text = if (drive == null) {
                            stringResource(R.string.waiting_for_gps)
                        } else {
                            stringResource(R.string.remaining, formatDistance(drive.remainingM))
                        },
                        fontSize = 22.sp,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(stringResource(R.string.stop), fontSize = 18.sp)
                    }
                }
                Phase.Arrived -> {
                    Text(stringResource(R.string.arrived), style = MaterialTheme.typography.headlineSmall)
                    PrimaryButton(stringResource(R.string.open_route), onOpenRoute)
                }
            }
            val message = when {
                state.problem == Problem.BadFile -> stringResource(R.string.error_bad_file)
                state.problem == Problem.NoLocation -> stringResource(R.string.error_no_gps_permission)
                state.problem == Problem.Other -> stringResource(R.string.error_generic)
                state.voiceMissing -> stringResource(R.string.speech_unavailable)
                else -> null
            }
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

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.settings))
    }
}

@Composable
private fun RouteSummary(name: String?, length: String, turns: Int) {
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
private fun PrimaryButton(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(label, fontSize = 20.sp)
    }
}
