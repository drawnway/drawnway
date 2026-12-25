package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.Aboard
import app.drawnway.BREAKS_AFTER_MIN
import app.drawnway.CurveStrength
import app.drawnway.FIRST_ALERT_KPH
import app.drawnway.LightDetour
import app.drawnway.MapZoom
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RiddenVehicle
import app.drawnway.RouteChoice
import app.drawnway.SPEED_MARGINS_KPH
import app.drawnway.SPEED_MARGINS_PERCENT
import app.drawnway.ThemeChoice
import app.drawnway.UnitSystem
import app.drawnway.WayBackChoice
import app.drawnway.hasSmallWindows
import app.drawnway.steppedAlertKph

/** The speed shown while driving, and the warning above a speed the driver chooses. */
@Composable
internal fun SpeedChoices(
    preferences: Preferences,
    units: UnitSystem,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.speed))
    // The one switch that stops every route line the app would send by itself.
    SwitchRow(stringResource(R.string.lookups_switch), preferences.onlineLookups) { on -> change { it.copy(onlineLookups = on) } }
    Note(stringResource(R.string.lookups_note))
    SwitchRow(stringResource(R.string.speedometer), preferences.speedometer) { on -> change { it.copy(speedometer = on) } }
    SwitchRow(stringResource(R.string.road_limits), preferences.roadLimits) { on -> change { it.copy(roadLimits = on) } }
    if (preferences.roadLimits) {
        SwitchRow(stringResource(R.string.road_limit_estimates), preferences.roadLimitEstimates) { on ->
            change { it.copy(roadLimitEstimates = on) }
        }
        SwitchRow(stringResource(R.string.limit_only_above), preferences.limitOnlyAbove) { on -> change { it.copy(limitOnlyAbove = on) } }
    }
    SwitchRow(stringResource(R.string.camera_alerts), preferences.cameraAlerts) { on -> change { it.copy(cameraAlerts = on) } }
    Note(stringResource(R.string.camera_law_note))
    SwitchRow(stringResource(R.string.red_light_alerts), preferences.redLightAlerts) { on -> change { it.copy(redLightAlerts = on) } }
    SwitchRow(stringResource(R.string.zone_alerts), preferences.zoneAlerts) { on -> change { it.copy(zoneAlerts = on) } }
    SwitchRow(stringResource(R.string.bump_alerts), preferences.bumpAlerts) { on -> change { it.copy(bumpAlerts = on) } }
    SwitchRow(stringResource(R.string.crossing_alerts), preferences.crossingAlerts) { on -> change { it.copy(crossingAlerts = on) } }
    SwitchRow(stringResource(R.string.rough_alerts), preferences.roughAlerts) { on -> change { it.copy(roughAlerts = on) } }
    SwitchRow(stringResource(R.string.road_marks), preferences.roadMarks) { on -> change { it.copy(roadMarks = on) } }
    AssistAlertChoices(preferences, change)
    val alert = preferences.speedAlertKph
    SwitchRow(stringResource(R.string.speed_warning), alert != null) { on ->
        change { it.copy(speedAlertKph = if (on) FIRST_ALERT_KPH else null) }
    }
    if (alert != null) {
        AlertSpeed(alert, units) { kph -> change { it.copy(speedAlertKph = kph) } }
        SwitchRow(stringResource(R.string.speed_sound), preferences.speedSound) { on -> change { it.copy(speedSound = on) } }
        Note(stringResource(R.string.speed_warning_sign_first))
        MarginChoices(preferences, units, change)
    }
}

/** How far over the limit the warning starts: in the unit of the speed, or as a share of the limit. */
@Composable
private fun MarginChoices(
    preferences: Preferences,
    units: UnitSystem,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val percent = preferences.speedMarginPercent
    Column(Modifier.selectableGroup()) {
        for (margin in SPEED_MARGINS_KPH) {
            val over = "${shownSpeed(margin.toDouble(), units)} ${speedUnit(units)}"
            val label =
                if (margin == 0) {
                    stringResource(R.string.speed_margin_none)
                } else {
                    stringResource(R.string.speed_margin_over, over)
                }
            Choice(label, percent == 0 && preferences.speedMarginKph == margin) {
                change { it.copy(speedMarginKph = margin, speedMarginPercent = 0) }
            }
        }
        for (share in SPEED_MARGINS_PERCENT) {
            Choice(stringResource(R.string.speed_margin_over, "$share%"), percent == share) {
                change { it.copy(speedMarginPercent = share) }
            }
        }
    }
}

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
            Choice(stringResource(choice.label), preferences.routeChoice == choice) { change { it.copy(routeChoice = choice) } }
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
    if (preferences.ridden == RiddenVehicle.Car && !preferences.largeVehicle.on) AboardChoices(preferences, change)
    SwitchRow(stringResource(R.string.road_unlit_counts), preferences.unlitCounts) { on -> change { it.copy(unlitCounts = on) } }
    SwitchRow(stringResource(R.string.lit_streets), preferences.litStreets) { on -> change { it.copy(litStreets = on) } }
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

/** The warning speed with a button on each side to lower and raise it. */
@Composable
private fun AlertSpeed(
    kph: Int,
    units: UnitSystem,
    onChange: (Int) -> Unit,
) {
    val shown = "${shownSpeed(kph.toDouble(), units)} ${speedUnit(units)}"
    val lower = stringResource(R.string.speed_lower)
    val raise = stringResource(R.string.speed_raise)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 24.dp),
    ) {
        Text(stringResource(R.string.speed_warn_above, shown), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FilledTonalIconButton(
            onClick = { onChange(steppedAlertKph(kph, units, up = false)) },
            modifier = Modifier.size(48.dp).semantics { contentDescription = lower },
        ) { Text("\u2212", fontSize = 22.sp) }
        FilledTonalIconButton(
            onClick = { onChange(steppedAlertKph(kph, units, up = true)) },
            modifier = Modifier.padding(start = 8.dp).size(48.dp).semantics { contentDescription = raise },
        ) { Text("+", fontSize = 22.sp) }
    }
}

/** Light or dark, and the switch that trades a smooth map for battery. */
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
    SwitchRow(stringResource(R.string.clear_colors), preferences.clearColors) { on -> change { it.copy(clearColors = on) } }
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
    SwitchRow(stringResource(R.string.north_up), preferences.northUp) { on -> change { it.copy(northUp = on) } }
    SwitchRow(stringResource(R.string.junction_view), preferences.junctionView) { on -> change { it.copy(junctionView = on) } }
    SwitchRow(stringResource(R.string.road_name), preferences.roadName) { on -> change { it.copy(roadName = on) } }
    GroupTitle(stringResource(R.string.way_back))
    Column(Modifier.selectableGroup()) {
        for (choice in WayBackChoice.entries) {
            Choice(stringResource(choice.label), preferences.wayBack == choice) { change { it.copy(wayBack = choice) } }
        }
    }
    SwitchRow(stringResource(R.string.offer_parking), preferences.offerParking) { on -> change { it.copy(offerParking = on) } }
    SwitchRow(stringResource(R.string.ask_recalculate), preferences.askToRecalculate) { on ->
        change { it.copy(askToRecalculate = on) }
    }
    if (!preferences.flatMap) {
        SwitchRow(stringResource(R.string.buildings_3d), preferences.buildings) { on -> change { it.copy(buildings = on) } }
    }
}

/** How the app behaves around the trip: the screen, the battery, what it shows besides the map. */
@Composable
internal fun ScreenChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.settings_screen))
    SwitchRow(stringResource(R.string.battery_saver), preferences.saveBattery) { on -> change { it.copy(saveBattery = on) } }
    SwitchRow(stringResource(R.string.vibrate), preferences.vibrate) { on -> change { it.copy(vibrate = on) } }
    SwitchRow(stringResource(R.string.road_alert_popups), preferences.roadAlertPopups) { on -> change { it.copy(roadAlertPopups = on) } }
    SwitchRow(stringResource(R.string.over_lock_screen), preferences.overLockScreen) { on -> change { it.copy(overLockScreen = on) } }
    if (LocalContext.current.hasSmallWindows()) {
        SwitchRow(stringResource(R.string.floating_window), preferences.floatingWindow) { on -> change { it.copy(floatingWindow = on) } }
    }
    SwitchRow(stringResource(R.string.music_buttons), preferences.musicButtons) { on -> change { it.copy(musicButtons = on) } }
    SwitchRow(stringResource(R.string.hints), preferences.hints) { on -> change { it.copy(hints = on) } }
}
