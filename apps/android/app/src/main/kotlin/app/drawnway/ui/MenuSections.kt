package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.drawnway.Aboard
import app.drawnway.BREAKS_AFTER_MIN
import app.drawnway.CurveStrength
import app.drawnway.LightDetour
import app.drawnway.MapZoom
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RiddenVehicle
import app.drawnway.RouteChoice
import app.drawnway.ThemeChoice
import app.drawnway.WayBackChoice
import app.drawnway.hasSmallWindows
import app.drawnway.learningTaken

/** The break suggested after a long time at the wheel: whether, and after how long. */
@Composable
internal fun BreakChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.breaks))
    val after = preferences.breakAfterMin
    SwitchRow(stringResource(R.string.break_suggest), after != null) { on ->
        change { it.copy(breakAfterMin = if (on) Preferences().breakAfterMin else null) }
    }
    if (after != null) {
        Column(Modifier.selectableGroup()) {
            for (minutes in BREAKS_AFTER_MIN) {
                val hours = minutes / MINUTES_IN_HOUR
                val label = pluralStringResource(R.plurals.break_after_hours, hours, hours)
                Choice(label, after == minutes) { change { it.copy(breakAfterMin = minutes) } }
            }
        }
    }
}

private const val MINUTES_IN_HOUR = 60

/** Whether a turn missed before is told of earlier, and the way to forget those turns. */
@Composable
internal fun MissedTurnChoices(
    preferences: Preferences,
    hasTurns: Boolean,
    onForget: () -> Unit,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.missed_turns))
    SwitchRow(stringResource(R.string.missed_turns_earlier), preferences.missedTurns) { on ->
        change { it.copy(missedTurns = on) }
    }
    if (hasTurns) MenuRow(stringResource(R.string.missed_turns_forget), onClick = onForget)
}

/** Which road route is asked for when the driver asks for one to a place. */
@Composable
internal fun RoadRouteChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.route_style))
    Column(Modifier.selectableGroup()) {
        for (choice in RouteChoice.entries) {
            Choice(stringResource(choice.label), preferences.routeChoice == choice, stringResource(choice.about)) {
                change { it.copy(routeChoice = choice) }
            }
        }
    }
    if (preferences.routeChoice == RouteChoice.Curvy) {
        GroupTitle(stringResource(R.string.curves_title))
        Column(Modifier.selectableGroup()) {
            for (strength in CurveStrength.entries) {
                Choice(stringResource(strength.label), preferences.curveStrength == strength) {
                    change { it.copy(curveStrength = strength) }
                }
            }
        }
    }
    if (preferences.routeChoice == RouteChoice.Comfortable) LightChoices(preferences, change)
    // The shortest way is weighed by distance alone, and the route service has no say on
    // highways or tolls for a scooter, so there is nothing to avoid with either.
    if (preferences.routeChoice != RouteChoice.Shortest && preferences.ridden != RiddenVehicle.Scooter) {
        SwitchRow(stringResource(R.string.route_avoid_highways), preferences.avoidHighways) { on ->
            change { it.copy(avoidHighways = on) }
        }
        SwitchRow(stringResource(R.string.route_avoid_tolls), preferences.avoidTolls) { on -> change { it.copy(avoidTolls = on) } }
    }
    if (preferences.routeChoice == RouteChoice.Shortest || preferences.ridden == RiddenVehicle.Scooter) {
        Note(stringResource(R.string.route_avoid_none))
    }
    SwitchRow(stringResource(R.string.route_avoid_ferries), preferences.avoidFerries) { on -> change { it.copy(avoidFerries = on) } }
    SwitchRow(stringResource(R.string.route_avoid_unpaved), preferences.avoidUnpaved) { on -> change { it.copy(avoidUnpaved = on) } }
    SwitchRow(stringResource(R.string.route_avoid_low_emission), preferences.avoidLowEmission) { on ->
        change { it.copy(avoidLowEmission = on) }
    }
    SwitchRow(stringResource(R.string.route_avoid_floods), preferences.avoidFloods) { on -> change { it.copy(avoidFloods = on) } }
}

/** What of the routes few people change. */
@Composable
internal fun RoadRouteExtras(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    SwitchRow(stringResource(R.string.road_unlit_counts), preferences.unlitCounts) { on -> change { it.copy(unlitCounts = on) } }
    SwitchRow(stringResource(R.string.usual_first), preferences.usualFirst) { on -> change { it.learningTaken(on) } }
    SwitchRow(stringResource(R.string.lit_streets), preferences.litStreets) { on -> change { it.copy(litStreets = on) } }
    Reveal(preferences.litStreets) {
        SwitchRow(stringResource(R.string.prefer_lit), preferences.preferLit) { on -> change { it.copy(preferLit = on) } }
    }
    SwitchRow(stringResource(R.string.ask_recalculate), preferences.askToRecalculate) { on ->
        change { it.copy(askToRecalculate = on) }
    }
    SwitchRow(stringResource(R.string.offer_parking), preferences.offerParking) { on -> change { it.copy(offerParking = on) } }
    if (preferences.ridden == RiddenVehicle.Car && !preferences.largeVehicle.on) AboardChoices(preferences, change)
}

/** Whether a comfortable route crosses at lights, and how much longer it may take for that. */
@Composable
private fun LightChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    SwitchRow(stringResource(R.string.light_crossings), preferences.lightCrossings) { on -> change { it.copy(lightCrossings = on) } }
    if (!preferences.lightCrossings) return
    // It is done with the counts, which are read online or from a region on the phone.
    if (!preferences.crossesAtLights) Note(stringResource(R.string.light_crossings_needs))
    Column(Modifier.selectableGroup()) {
        for (detour in LightDetour.entries) {
            Choice(stringResource(detour.label), preferences.lightDetour == detour) { change { it.copy(lightDetour = detour) } }
        }
    }
}

/** How many people are in the car. With two or more a route may take the lanes kept for them. */
@Composable
private fun AboardChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.aboard_title))
    Column(Modifier.selectableGroup()) {
        for (aboard in Aboard.entries) {
            Choice(stringResource(aboard.label), preferences.aboard == aboard) { change { it.copy(aboard = aboard) } }
        }
    }
    Note(stringResource(R.string.aboard_note))
}

/** How the map looks. What most people change is first, the rest under [MoreChoices]. */
@Composable
internal fun MapChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.theme))
    Column(Modifier.selectableGroup()) {
        for (theme in ThemeChoice.entries) {
            Choice(stringResource(theme.label), preferences.theme == theme) { change { it.copy(theme = theme) } }
        }
    }
    GroupTitle(stringResource(R.string.map_view))
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.map_view_3d), !preferences.flatMap) { change { it.copy(flatMap = false) } }
        Choice(stringResource(R.string.map_view_2d), preferences.flatMap) { change { it.copy(flatMap = true) } }
    }
    GroupTitle(stringResource(R.string.map_distance))
    Column(Modifier.selectableGroup()) {
        for (zoom in MapZoom.entries) {
            Choice(stringResource(zoom.label), preferences.zoom == zoom) { change { it.copy(zoom = zoom) } }
        }
    }
    MoreChoices(SettingsPage.Map) {
        SwitchRow(stringResource(R.string.clear_colors), preferences.clearColors) { on -> change { it.copy(clearColors = on) } }
        SwitchRow(stringResource(R.string.north_up), preferences.northUp) { on -> change { it.copy(northUp = on) } }
        SwitchRow(stringResource(R.string.junction_view), preferences.junctionView) { on -> change { it.copy(junctionView = on) } }
        SwitchRow(stringResource(R.string.road_name), preferences.roadName) { on -> change { it.copy(roadName = on) } }
        SwitchRow(stringResource(R.string.road_marks), preferences.roadMarks) { on -> change { it.copy(roadMarks = on) } }
        if (!preferences.flatMap) {
            SwitchRow(stringResource(R.string.buildings_3d), preferences.buildings) { on -> change { it.copy(buildings = on) } }
        }
    }
}

/** What is done when the driver leaves the route. */
@Composable
internal fun WayBackChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.way_back))
    Column(Modifier.selectableGroup()) {
        for (choice in WayBackChoice.entries) {
            Choice(stringResource(choice.label), preferences.wayBack == choice) { change { it.copy(wayBack = choice) } }
        }
    }
    SwitchRow(stringResource(R.string.leaving_said), preferences.leavingSaid) { on -> change { it.copy(leavingSaid = on) } }
}

/** Whether the system shows what the app has to say, looked at again on each return from its settings. */
@Composable
private fun rememberNotificationsAllowed(): Boolean {
    val manager = NotificationManagerCompat.from(LocalContext.current)
    var allowed by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    LifecycleResumeEffect(manager) {
        allowed = manager.areNotificationsEnabled()
        onPauseOrDispose {}
    }
    return allowed
}

/** How the app behaves around the trip: the screen, the battery, what it shows besides the map. */
@Composable
internal fun ScreenChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.settings_screen))
    SwitchRow(stringResource(R.string.battery_saver), preferences.saveBattery) { on -> change { it.copy(saveBattery = on) } }
    SwitchRow(stringResource(R.string.hints), preferences.hints) { on -> change { it.copy(hints = on) } }
    MoreChoices(SettingsPage.General) {
        SwitchRow(stringResource(R.string.vibrate), preferences.vibrate) { on -> change { it.copy(vibrate = on) } }
        SwitchRow(stringResource(R.string.road_alert_popups), preferences.roadAlertPopups) { on ->
            change { it.copy(roadAlertPopups = on) }
        }
        if (preferences.roadAlertPopups && !rememberNotificationsAllowed()) {
            RefusedPermission(stringResource(R.string.road_alert_popups_refused))
        }
        SwitchRow(stringResource(R.string.over_lock_screen), preferences.overLockScreen) { on -> change { it.copy(overLockScreen = on) } }
        if (LocalContext.current.hasSmallWindows()) {
            SwitchRow(stringResource(R.string.floating_window), preferences.floatingWindow) { on ->
                change { it.copy(floatingWindow = on) }
            }
        }
        SwitchRow(stringResource(R.string.music_buttons), preferences.musicButtons) { on -> change { it.copy(musicButtons = on) } }
    }
}
