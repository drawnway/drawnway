package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.core.Carpool
import app.drawnway.core.DriveNotice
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

    /** A school zone this far, or none left to go. */
    data class School(
        val distanceM: Double,
    ) : Advice

    data object LowSun : Advice

    data class Lane(
        val lane: Carpool,
    ) : Advice
}

/**
 * A toll asks for the money and the lane, so it comes first, and then a zone still ahead. Inside
 * one the card stays for long, so the sun is told over it.
 */
internal fun adviceShown(
    zone: LowEmission?,
    sunGlare: Boolean,
    toll: TollAhead?,
    carpool: Carpool? = null,
    schoolM: Double? = null,
): Advice? =
    when {
        toll != null -> Advice.Toll(toll)
        schoolM != null -> Advice.School(schoolM)
        zone != null && zone.distanceM > 0.0 -> Advice.Zone(zone)
        sunGlare -> Advice.LowSun
        carpool != null -> Advice.Lane(carpool)
        else -> zone?.let(Advice::Zone)
    }

@Composable
internal fun AdviceCard(drive: StateFlow<DriveState?>) {
    val state = drive.collectAsStateWithLifecycle().value ?: return
    val close = LocalCloseNotice.current
    when (val advice = adviceShown(state.lowEmission, state.sunGlare, state.toll, state.carpool, state.schoolM)) {
        is Advice.Toll -> TollCard(advice.toll) { close(DriveNotice.TOLL) }
        is Advice.Zone -> LowEmissionCard(advice.zone) { close(DriveNotice.LOW_EMISSION) }
        is Advice.School -> SchoolCard(advice.distanceM) { close(DriveNotice.SCHOOL) }
        is Advice.Lane -> CarpoolCard(advice.lane) { close(DriveNotice.CARPOOL) }
        Advice.LowSun -> LowSunCard { close(DriveNotice.LOW_SUN) }
        null -> Unit
    }
}

@Composable
private fun LowEmissionCard(
    zone: LowEmission,
    onClose: () -> Unit,
) {
    val inside = zone.distanceM <= 0.0
    val distance = if (inside) null else rememberDistanceText(zone.distanceM)
    val title = stringResource(if (inside) R.string.low_emission_inside else R.string.low_emission_ahead)
    val spoken = listOfNotNull(title, distance, zone.name).joinToString(", ")
    val announced = rememberSpokenAlert(listOfNotNull(title, zone.name).joinToString(", "), zone.distanceM)
    NoticeCard(R.drawable.ic_map_low_emission, spoken, onClose, announced) { DistanceAndName(distance, title) }
}

@Composable
private fun SchoolCard(
    distanceM: Double,
    onClose: () -> Unit,
) {
    val distance = if (distanceM <= 0.0) null else rememberDistanceText(distanceM)
    val title = stringResource(R.string.school_zone)
    val spoken = listOfNotNull(title, distance).joinToString(", ")
    val announced = rememberSpokenAlert(title, distanceM)
    NoticeCard(R.drawable.ic_map_school, spoken, onClose, announced) { DistanceAndName(distance, title) }
}

/** Told for the first stretch of the lane only, so it goes by itself. The signs on the road decide. */
@Composable
private fun CarpoolCard(
    lane: Carpool,
    onClose: () -> Unit,
) {
    val people = lane.people?.let { stringResource(R.string.carpool_people, it.toInt()) }
    val title = stringResource(if (lane.wholeRoad) R.string.carpool_road else R.string.carpool_lane)
    NoticeCard(R.drawable.ic_map_carpool, listOfNotNull(title, people).joinToString(", "), onClose) {
        DistanceAndName(people, title)
    }
}

@Composable
private fun LowSunCard(onClose: () -> Unit) {
    val title = stringResource(R.string.low_sun_ahead)
    NoticeCard(null, title, onClose) { DistanceAndName(null, title) }
}
