package app.drawnway.ui

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.RouteWeather
import app.drawnway.core.Forecast
import app.drawnway.core.WeatherAhead
import app.drawnway.core.WeatherKind
import java.time.ZoneId

internal const val FORECAST_SITE = "https://open-meteo.com/"
private const val SECONDS_PER_MINUTE = 60L

/** What became of the question of the weather on the way. */
private sealed interface Question {
    data object NotYet : Question

    data object Asking : Question

    data class Known(
        val forecast: Forecast?,
    ) : Question
}

/** The weather on the way, asked for only at a tap: rough places of the route go to the services for it. */
@Composable
internal fun WeatherRows(
    route: LoadedRoute,
    ask: RouteWeather,
) {
    var forecast by remember(route.line) { mutableStateOf<Question>(Question.NotYet) }
    LaunchedEffect(route.line, forecast == Question.Asking) {
        if (forecast == Question.Asking) forecast = Question.Known(ask.forecast(route.line, route.seconds))
    }
    when (val now = forecast) {
        Question.NotYet -> {
            OutlinedButton({ forecast = Question.Asking }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.weather_ask))
            }
        }

        Question.Asking -> {
            Text(stringResource(R.string.weather_asking))
        }

        is Question.Known -> {
            // What an agency warns of comes before what a forecast expects.
            WarningRows(route, ask.warnings)
            // One that does not reach past the start tells nothing.
            now.forecast?.takeIf { it.knownToM != 0.0 }?.let { Ahead(it) } ?: Text(stringResource(R.string.weather_none))
        }
    }
}

@Composable
private fun Ahead(forecast: Forecast) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            forecast.knownToM?.let { Text(stringResource(R.string.weather_known_to, rememberDistanceText(it))) }
            if (forecast.ahead.isEmpty()) Text(stringResource(R.string.weather_clear))
            forecast.ahead.forEach { Text(weatherText(it)) }
        }
        // The licence of the forecast asks for its name and a link beside it.
        SourceLink(stringResource(R.string.weather_credit), FORECAST_SITE)
    }
}

/** The name of who gave the data, which opens their page. */
@Composable
internal fun SourceLink(
    name: String,
    site: String,
) {
    val color = MaterialTheme.colorScheme.primary
    val link =
        remember(name, site, color) {
            val style = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
            buildAnnotatedString { withLink(LinkAnnotation.Url(site, style)) { append(name) } }
        }
    Text(link, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun weatherText(ahead: WeatherAhead): String {
    val kind = stringResource(ahead.kind.text())
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm")
    val time = formatClock(ahead.atUnix / SECONDS_PER_MINUTE, ZoneId.systemDefault(), locale, pattern)
    return if (ahead.fromM > 0.0) {
        stringResource(R.string.weather_from, kind, rememberDistanceText(ahead.fromM), time)
    } else {
        stringResource(R.string.weather_from_start, kind)
    }
}

@StringRes
private fun WeatherKind.text(): Int =
    when (this) {
        WeatherKind.RAIN -> R.string.weather_rain
        WeatherKind.HEAVY_RAIN -> R.string.weather_heavy_rain
        WeatherKind.ICE -> R.string.weather_ice
        WeatherKind.SNOW -> R.string.weather_snow
        WeatherKind.STORM -> R.string.weather_storm
        WeatherKind.FOG -> R.string.weather_fog
        WeatherKind.STRONG_WIND -> R.string.weather_wind
    }
