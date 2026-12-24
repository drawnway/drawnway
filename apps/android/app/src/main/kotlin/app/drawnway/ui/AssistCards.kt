package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.core.DriveState
import app.drawnway.core.LowEmission
import app.drawnway.core.TollAhead
import kotlinx.coroutines.flow.StateFlow

/** What the trip says of the way beside the road's own alerts, one at a time. */
internal sealed interface Advice {
    data class Toll(
        val toll: TollAhead,
    ) : Advice

    data class Zone(
        val zone: LowEmission,
    ) : Advice

    data object LowSun : Advice
}

/**
 * A toll asks for the money and the lane, so it comes first, and then a zone still ahead. Inside
 * one the card stays for long, so the sun is told over it.
 */
internal fun adviceShown(
    zone: LowEmission?,
    sunGlare: Boolean,
    toll: TollAhead?,
): Advice? =
    when {
        toll != null -> Advice.Toll(toll)
        zone != null && zone.distanceM > 0.0 -> Advice.Zone(zone)
        sunGlare -> Advice.LowSun
        else -> zone?.let(Advice::Zone)
    }

@Composable
internal fun AdviceCard(drive: StateFlow<DriveState?>) {
    val state = drive.collectAsStateWithLifecycle().value ?: return
    var closed by rememberSaveable { mutableStateOf<Double?>(null) }
    val stillClosed = closedToll(closed, state.toll)
    SideEffect { closed = stillClosed }
    when (val advice = adviceShown(state.lowEmission, state.sunGlare, state.toll.takeIf { stillClosed == null })) {
        is Advice.Toll -> TollCard(advice.toll) { closed = advice.toll.distanceM }
        is Advice.Zone -> LowEmissionCard(advice.zone)
        Advice.LowSun -> LowSunCard()
        null -> Unit
    }
}

@Composable
private fun LowEmissionCard(zone: LowEmission) {
    val inside = zone.distanceM <= 0.0
    val distance = if (inside) null else rememberDistanceText(zone.distanceM)
    val title = stringResource(if (inside) R.string.low_emission_inside else R.string.low_emission_ahead)
    val spoken = listOfNotNull(title, distance, zone.name).joinToString(", ")
    NoticeCard(R.drawable.ic_map_low_emission, spoken) { DistanceAndName(distance, title) }
}

@Composable
private fun LowSunCard() {
    val title = stringResource(R.string.low_sun_ahead)
    NoticeCard(null, title) { DistanceAndName(null, title) }
}
