package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.UnitSystem
import app.drawnway.core.HeightAt
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

private const val FEET_A_METER = 3.28084

/** Ground this flat is drawn flat: stretched to the whole height it would look like a hill. */
private const val LEAST_RISE_M = 50.0

/** What became of the question of how a line climbs. */
private sealed interface Climb {
    data object NotAsked : Climb

    data object Asking : Climb

    data class Known(
        val heights: RouteHeights?,
    ) : Climb
}

/** How the line goes up and down, asked for only at a tap: the line goes to the route service for it. */
@Composable
internal fun Climbs(
    line: List<Point>,
    ask: suspend (List<Point>) -> RouteHeights?,
) {
    var climb by remember(line) { mutableStateOf<Climb>(Climb.NotAsked) }
    LaunchedEffect(line, climb == Climb.Asking) {
        if (climb == Climb.Asking) climb = Climb.Known(ask(line))
    }
    when (val now = climb) {
        Climb.NotAsked -> {
            OutlinedButton({ climb = Climb.Asking }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.plan_climbs))
            }
        }

        Climb.Asking -> {
            Text(stringResource(R.string.plan_climbs_asking))
        }

        is Climb.Known -> {
            now.heights?.let { Heights(it) } ?: Text(stringResource(R.string.plan_climbs_none))
        }
    }
}

@Composable
private fun Heights(heights: RouteHeights) {
    val units = LocalUnits.current
    val locale = LocalResources.current.configuration.locales[0]
    val up = heightText(heights.upM, units, locale)
    val down = heightText(heights.downM, units, locale)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.plan_climbs_sum, up, down), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        val color = MaterialTheme.colorScheme.primary
        Canvas(Modifier.fillMaxWidth().height(64.dp)) {
            val path = Path()
            profile(heights.along).forEachIndexed { index, (across, high) ->
                val x = across * size.width
                val y = (1 - high) * size.height
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
        }
    }
}

/** The heights as points of a drawing one wide and one high, from its lower left corner. */
internal fun profile(along: List<HeightAt>): List<Pair<Float, Float>> {
    if (along.isEmpty()) return emptyList()
    val length = along.last().atM.coerceAtLeast(1.0)
    val lowest = along.minOf { it.heightM }
    val rise = (along.maxOf { it.heightM } - lowest).coerceAtLeast(LEAST_RISE_M)
    return along.map { (it.atM / length).toFloat() to ((it.heightM - lowest) / rise).toFloat() }
}

/** A height in whole meters or feet: a hill is never written in kilometers. */
internal fun heightText(
    meters: Double,
    units: UnitSystem,
    locale: Locale,
): String {
    val imperial = units == UnitSystem.Imperial
    val amount = NumberFormat.getIntegerInstance(locale).format((if (imperial) meters * FEET_A_METER else meters).roundToInt())
    return if (imperial) "$amount ft" else "$amount m"
}
