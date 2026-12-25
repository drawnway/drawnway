package app.drawnway.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.drawnway.ElectricCar
import app.drawnway.R
import app.drawnway.USUAL_PERCENT
import app.drawnway.core.ChargeReach
import app.drawnway.core.Point
import app.drawnway.core.chargeReach
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint

private const val FULL = 100
private const val WORDS_SHARE = 0.55f

/** Opens the map with how far the charge of [car] goes. Not there while its battery is not described. */
@Composable
internal fun ReachButton(car: ElectricCar) {
    if (car.battery(FULL) == null) return
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton({ open = true }, Modifier.padding(horizontal = 24.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.reach_open))
    }
    if (!open) return
    PageDialog({ open = false }) { close ->
        Column {
            PageTitle(stringResource(R.string.reach_title), onBack = close)
            val context = LocalContext.current
            val here by produceState(context.lastKnownPoint()) { herePoint(context, approximate = true)?.let { value = it } }
            val from = here
            if (from == null) {
                Text(stringResource(R.string.reach_no_here), Modifier.padding(20.dp))
            } else {
                BoxWithConstraints {
                    val words = maxHeight * WORDS_SHARE
                    Column { ReachFrom(from, car, words) }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.ReachFrom(
    here: Point,
    car: ElectricCar,
    /** What the words may take from the map, at a large font. */
    wordsHeight: Dp,
) {
    var percent by rememberSaveable { mutableIntStateOf(USUAL_PERCENT) }
    val reach = remember(here, car, percent) { reachOf(here, car, percent) }
    // The map keeps the frame of a full battery, so that the circles are seen to grow and shrink.
    val frame = remember(here, car) { reachOf(here, car, FULL)?.mostLine.orEmpty() }
    TwoLinesMap(reach?.likelyLine.orEmpty(), reach?.mostLine.orEmpty(), Modifier.weight(1f).fillMaxWidth(), frame)
    Column(
        Modifier
            .heightIn(max = wordsHeight)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        BatteryNow(percent) { percent = it }
        if (reach == null) {
            Text(stringResource(R.string.reach_none, car.reservePercent), color = MaterialTheme.colorScheme.error)
        } else {
            Legend(stringResource(R.string.reach_likely, rememberDistanceText(reach.likelyM)), dashed = false)
            Legend(stringResource(R.string.reach_most, rememberDistanceText(reach.mostM)), dashed = true)
        }
        Text(
            stringResource(R.string.reach_note, car.reservePercent),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

private fun reachOf(
    here: Point,
    car: ElectricCar,
    percent: Int,
): ChargeReach? = car.battery(percent)?.let { chargeReach(here, it) }
