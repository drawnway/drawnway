package app.drawnway.ui

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.core.OfficialWarning
import app.drawnway.core.Point
import app.drawnway.core.WarningLevel
import app.drawnway.core.WarningSource
import app.drawnway.core.Warnings
import java.time.ZoneId

private const val SECONDS_PER_MINUTE = 60L

/** The official warnings on the way. Nothing where no service gives them. */
@Composable
internal fun WarningRows(
    route: LoadedRoute,
    ask: suspend (List<Point>, Double?) -> Warnings?,
) {
    val answer by produceState<Warnings?>(null, route.line) { value = ask(route.line, route.seconds) }
    val warnings = answer ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            warnings.ahead.forEach { Text(warningText(it)) }
            when {
                !warnings.complete -> Text(stringResource(R.string.warnings_incomplete))
                warnings.ahead.isEmpty() -> Text(stringResource(R.string.warnings_none))
            }
        }
        warnings.ahead
            .map { it.source }
            .distinct()
            .forEach { SourceLink(it.agency, it.site) }
    }
}

@Composable
private fun warningText(warning: OfficialWarning): String {
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "dMMMHm" else "dMMMhm")
    val until = formatClock(warning.untilUnix / SECONDS_PER_MINUTE, ZoneId.systemDefault(), locale, pattern)
    val level = stringResource(warning.level.text())
    return if (warning.fromM > 0.0) {
        stringResource(R.string.warning_from, warning.title, level, rememberDistanceText(warning.fromM), until)
    } else {
        stringResource(R.string.warning_from_start, warning.title, level, until)
    }
}

/** The names of the agencies are not translated. */
internal val WarningSource.agency: String
    get() =
        when (this) {
            WarningSource.NWS -> "National Weather Service"
            WarningSource.INMET -> "INMET, Instituto Nacional de Meteorologia"
        }

internal val WarningSource.site: String
    get() =
        when (this) {
            WarningSource.NWS -> "https://www.weather.gov/alerts"
            WarningSource.INMET -> "https://avisos.inmet.gov.br/"
        }

@StringRes
private fun WarningLevel.text(): Int =
    when (this) {
        WarningLevel.MODERATE -> R.string.warning_moderate
        WarningLevel.SEVERE -> R.string.warning_severe
        WarningLevel.EXTREME -> R.string.warning_extreme
    }
