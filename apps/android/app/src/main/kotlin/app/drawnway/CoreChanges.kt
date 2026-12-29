package app.drawnway

import app.drawnway.core.Core
import app.drawnway.core.Update

/** What the core is told when the choices go from [before] to [after]: only what changed. */
internal fun coreChanges(
    before: Preferences,
    after: Preferences,
): List<Core.(ULong) -> Update?> =
    buildList {
        if (after.speedMargin() != before.speedMargin()) add { now -> setSpeedMargin(after, now) }
        if (after.roadAlertSwitches() != before.roadAlertSwitches()) add { now -> setRoadAlerts(after, now) }
        if (after.coreUnits() != before.coreUnits()) add { now -> setUnits(after.coreUnits(), now) }
        if (after.coreTalk() != before.coreTalk()) add { now -> setTalk(after.coreTalk(), now) }
        // Switched off on the way, what was forecast is not told either.
        if (before.tellsWeather && !after.tellsWeather) add { now -> setWeatherAhead(emptyList(), now) }
        if (after.speedAlertKph != before.speedAlertKph || after.breakAfterMin != before.breakAfterMin) {
            add { now ->
                setBreakReminder(after.breakAfterMin?.toUShort(), now)
                setSpeedLimit(after.speedAlertKph?.toUShort(), now)
            }
        }
    }
