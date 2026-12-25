package app.drawnway.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import app.drawnway.OwnAlertActions
import app.drawnway.core.OwnAlert

/** What the button, the map and the settings show of the driver's marks. */
@Immutable
internal data class OwnAlertsUi(
    val on: Boolean = false,
    val alerts: List<OwnAlert> = emptyList(),
    /** The kind of a mark is being chosen. */
    val marking: Boolean = false,
    val actions: OwnAlertActions = OwnAlertActions(),
)

internal val LocalOwnAlerts = staticCompositionLocalOf { OwnAlertsUi() }
