package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.Preferences
import app.drawnway.R

/** The helps of the road that have a switch each, beside the other road alerts. */
@Composable
internal fun AssistAlertChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    SwitchRow(stringResource(R.string.nearby_camera_alerts), preferences.nearbyCameraAlerts) { on ->
        change { it.copy(nearbyCameraAlerts = on) }
    }
    SwitchRow(stringResource(R.string.timed_limits), preferences.timedLimits) { on -> change { it.copy(timedLimits = on) } }
    SwitchRow(stringResource(R.string.low_emission_alerts), preferences.lowEmissionAlerts) { on ->
        change { it.copy(lowEmissionAlerts = on) }
    }
    SwitchRow(stringResource(R.string.toll_alerts), preferences.tollAlerts) { on -> change { it.copy(tollAlerts = on) } }
    SwitchRow(stringResource(R.string.kept_warnings), preferences.keptWarnings) { on -> change { it.copy(keptWarnings = on) } }
    SwitchRow(stringResource(R.string.sun_glare_alerts), preferences.sunGlareAlerts) { on -> change { it.copy(sunGlareAlerts = on) } }
}
