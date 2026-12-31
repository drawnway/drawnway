package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.FIRST_ALERT_KPH
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RoadAlert
import app.drawnway.SPEED_MARGINS_KPH
import app.drawnway.SPEED_MARGINS_PERCENT
import app.drawnway.UnitSystem
import app.drawnway.steppedAlertKph
import app.drawnway.withSound

/** What the driver is told of the road, and how: a switch for all of it, then one for each kind with its sound. */
@Composable
internal fun AlertsPage(
    preferences: Preferences,
    units: UnitSystem,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    // The one switch that stops every route line the app would send by itself.
    SwitchRow(stringResource(R.string.lookups_switch), preferences.onlineLookups) { on -> change { it.copy(onlineLookups = on) } }
    Note(stringResource(R.string.lookups_note))
    SpeedShown(preferences, units, change)
    GroupTitle(stringResource(R.string.alerts_title))
    SwitchRow(stringResource(R.string.alerts_all), preferences.roadAlerts) { on -> change { it.copy(roadAlerts = on) } }
    if (preferences.roadAlerts) {
        for (alert in RoadAlert.entries.filterNot { it.advanced }) AlertRow(alert, preferences, change)
        if (preferences.cameraAlerts) {
            SwitchRow(stringResource(R.string.cameras_only_over), preferences.camerasOnlyOver) { on ->
                change { it.copy(camerasOnlyOver = on) }
            }
        }
        Note(stringResource(R.string.camera_law_note))
        SwitchRow(stringResource(R.string.weather_tell), preferences.weatherAhead) { on -> change { it.copy(weatherAhead = on) } }
        Note(stringResource(R.string.weather_tell_note))
        if (preferences.floodAlerts) {
            Note(stringResource(R.string.flood_note))
            // On a drive with no route no other screen says who told of the places.
            FloodRow(LocalFloods.current?.takeIf { it.around })
        }
        OwnAlertSection(preferences, change)
    }
    MoreChoices(SettingsPage.Speed) {
        if (preferences.roadAlerts) {
            for (alert in RoadAlert.entries.filter { it.advanced }) AlertRow(alert, preferences, change)
            SwitchRow(stringResource(R.string.toll_price_said), preferences.tollPricesSaid) { on ->
                change { it.copy(tollPricesSaid = on) }
            }
        }
        if (preferences.roadAlerts && preferences.cameraAlerts) {
            SwitchRow(stringResource(R.string.nearby_camera_alerts), preferences.nearbyCameraAlerts) { on ->
                change { it.copy(nearbyCameraAlerts = on) }
            }
        }
        SwitchRow(stringResource(R.string.kept_warnings), preferences.keptWarnings) { on -> change { it.copy(keptWarnings = on) } }
        SwitchRow(stringResource(R.string.timed_limits), preferences.timedLimits) { on -> change { it.copy(timedLimits = on) } }
        if (preferences.roadLimits) {
            SwitchRow(stringResource(R.string.road_limit_estimates), preferences.roadLimitEstimates) { on ->
                change { it.copy(roadLimitEstimates = on) }
            }
            SwitchRow(stringResource(R.string.limit_only_above), preferences.limitOnlyAbove) { on ->
                change { it.copy(limitOnlyAbove = on) }
            }
        }
        if (preferences.warnsOfSpeed) MarginChoices(preferences, units, change)
    }
}

/** The speed on the screen, the limit beside it and the warning above it. */
@Composable
private fun SpeedShown(
    preferences: Preferences,
    units: UnitSystem,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.speed))
    SwitchRow(stringResource(R.string.speedometer), preferences.speedometer) { on -> change { it.copy(speedometer = on) } }
    SwitchRow(stringResource(R.string.road_limits), preferences.roadLimits) { on -> change { it.copy(roadLimits = on) } }
    if (preferences.roadLimits) {
        SwitchRow(stringResource(R.string.sign_warning), preferences.signWarning) { on -> change { it.copy(signWarning = on) } }
    }
    val alert = preferences.speedAlertKph
    SwitchRow(stringResource(R.string.speed_warning), alert != null) { on ->
        change { it.copy(speedAlertKph = if (on) FIRST_ALERT_KPH else null) }
    }
    if (alert != null) {
        AlertSpeed(alert, units) { kph -> change { it.copy(speedAlertKph = kph) } }
    }
    if (preferences.warnsOfSpeed) {
        SwitchRow(stringResource(R.string.speed_sound), preferences.speedSound) { on -> change { it.copy(speedSound = on) } }
        Note(stringResource(R.string.speed_warning_sign_first))
    }
}

/** One kind of alert: whether it is shown, and beside it whether it is said. */
@Composable
private fun AlertRow(
    alert: RoadAlert,
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val on = alert.wanted(preferences)
    val name = stringResource(alert.label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SwitchRow(name, on) { wanted -> change { alert.set(it, wanted) } } }
        val said = alert.sound !in preferences.quietAlerts
        val label = stringResource(R.string.alert_sound, name)
        IconToggleButton(
            checked = said,
            onCheckedChange = { sounds -> change { it.withSound(alert.sound, sounds) } },
            enabled = on,
            modifier = Modifier.padding(end = 12.dp).size(48.dp).semantics { contentDescription = label },
        ) {
            Icon(painterResource(if (said) R.drawable.ic_volume_on else R.drawable.ic_volume_off), contentDescription = null)
        }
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
    GroupTitle(stringResource(R.string.speed_margin_title))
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
