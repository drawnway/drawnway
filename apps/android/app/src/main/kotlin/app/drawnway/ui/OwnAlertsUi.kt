package app.drawnway.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import app.drawnway.OwnAlertActions
import app.drawnway.UiState
import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.ownAlertsInForce

/** What the button, the map and the settings show of the driver's marks. */
@Immutable
internal data class OwnAlertsUi(
    val on: Boolean = false,
    val alerts: List<OwnAlert> = emptyList(),
    /** The button to mark one is on the map: not in a demo nor in a pause. */
    val marks: Boolean = false,
    /** The kind of a mark is being chosen. */
    val marking: Boolean = false,
    /** The kind of the mark just kept, which can be taken back. */
    val fresh: OwnAlertKind? = null,
    /** Where the vehicle is now is known. */
    val placed: Boolean = true,
    val actions: OwnAlertActions = OwnAlertActions(),
)

internal val LocalOwnAlerts = staticCompositionLocalOf { OwnAlertsUi() }

internal fun UiState.ownAlertsUi(actions: OwnAlertActions) =
    OwnAlertsUi(
        on = preferences.ownAlertsInForce(),
        alerts = ownAlerts,
        marks = preferences.ownAlertsInForce() && !paused && !demo,
        marking = markingAlert,
        fresh = freshMark?.kind,
        placed = !signalLost,
        actions = actions,
    )
