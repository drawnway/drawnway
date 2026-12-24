package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.aheadName
import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.DriveState
import app.drawnway.core.HazardAhead
import app.drawnway.core.ZoneAhead
import app.drawnway.hazardShown
import app.drawnway.mapIcon
import kotlinx.coroutines.flow.StateFlow

private val ALERT_ICON = 44.dp
private val LIMIT_SIGN = 52.dp
private val LIMIT_RING = 5.dp
private val LIMIT_DIGITS = 20.dp
private val ESTIMATE_DIGITS = 16.dp
private val RING_DASH = 7.dp
private val RING_GAP = 4.dp

/** The red of a speed limit sign, the same on a light map and a dark one. */
private val SIGN_RED = Color(0xFFC62828)

/**
 * What the road has ahead that the driver should know of now, shown over the map under the
 * turn: it is about the road, so it sits with the road and not among the trip's numbers.
 * One shape for every such notice: what it is, how far, and the sign that goes with it.
 */
@Composable
internal fun PointAlertCard(drive: StateFlow<DriveState?>) {
    val state = drive.collectAsStateWithLifecycle().value ?: return
    val hazard = hazardShown(state.camera, state.hazard)
    if (state.camera == null && hazard == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.camera?.let { CameraCard(it) }
        hazard?.let { HazardCard(it) }
    }
}

/** The stretch of an average speed the vehicle is in. A camera inside it does not hide it: each has a card of its own. */
@Composable
internal fun ZoneAlertCard(drive: StateFlow<DriveState?>) {
    drive
        .collectAsStateWithLifecycle()
        .value
        ?.zone
        ?.let { ZoneCard(it) }
}

@Composable
private fun CameraCard(camera: CameraAhead) {
    val units = LocalUnits.current
    val redLight = camera.kind == CameraKind.RED_LIGHT
    val distance = camera.distanceM?.let { rememberDistanceText(it) }
    val name =
        when {
            redLight -> R.string.red_light_ahead
            distance == null -> R.string.camera_zone
            else -> R.string.camera_ahead
        }
    val title = stringResource(name)
    val limit = camera.limitKph?.let { shownSpeed(it.toDouble(), units) }
    val spoken = listOfNotNull(title, distance, limit?.let { "$it ${speedUnit(units)}" }).joinToString(", ")
    val icon = if (redLight) R.drawable.ic_map_red_light else R.drawable.ic_map_camera
    NoticeCard(icon, spoken) {
        DistanceAndName(distance, title)
        if (limit != null) LimitSign(limit.toString())
    }
}

/** A speed bump, a level crossing or a rough stretch coming up: something to slow down for. */
@Composable
private fun HazardCard(hazard: HazardAhead) {
    val distance = rememberDistanceText(hazard.distanceM)
    val title = stringResource(hazard.kind.aheadName)
    NoticeCard(hazard.kind.mapIcon, "$title, $distance") { DistanceAndName(distance, title) }
}

/** The distance large, the name under it. With no distance to give, the name takes its place. */
@Composable
private fun DistanceAndName(
    distance: String?,
    title: String,
) {
    Column {
        Text(distance ?: title, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        // Two lines: the name is what tells one warning from another, and it is long at a large font.
        if (distance != null) Text(title, fontSize = 16.sp, color = LocalHudColors.current.secondary, maxLines = 2)
    }
}

/** Inside an average speed zone: the average so far beside the limit. */
@Composable
private fun ZoneCard(zone: ZoneAhead) {
    val units = LocalUnits.current
    val title = stringResource(R.string.zone_title)
    val limit = zone.limitKph?.let { shownSpeed(it.toDouble(), units) }
    val average = zone.averageKph?.let { stringResource(R.string.zone_average, shownSpeed(it, units).toString()) }
    val over = if (zone.over) stringResource(R.string.zone_over) else null
    val spoken = listOfNotNull(title, limit?.let { "$it ${speedUnit(units)}" }, average, over).joinToString(", ")
    NoticeCard(R.drawable.ic_map_zone, spoken) {
        Column {
            if (average != null) AverageSpeed(average, zone.over)
            Text(title, fontSize = 16.sp, color = LocalHudColors.current.secondary, maxLines = 1)
        }
        if (limit != null) LimitSign(limit.toString())
    }
}

/** Over the limit it takes the fill and the ring of the speed readout: a shape, not only a color. */
@Composable
private fun AverageSpeed(
    text: String,
    over: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val hud = LocalHudColors.current
    Surface(
        shape = CircleShape,
        color = if (over) colors.error else hud.surface,
        contentColor = if (over) colors.onError else hud.onSurface,
        border = BorderStroke(SPEED_RING, colors.onError).takeIf { over },
    ) {
        Text(
            text,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = if (over) 12.dp else 0.dp),
        )
    }
}

@Composable
private fun NoticeCard(
    @DrawableRes icon: Int,
    spoken: String,
    content: @Composable RowScope.() -> Unit,
) {
    val hud = LocalHudColors.current
    Surface(
        color = hud.surface,
        contentColor = hud.onSurface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 6.dp,
        modifier =
            Modifier.clearAndSetSemantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Icon(painterResource(icon), null, Modifier.size(ALERT_ICON), Color.Unspecified)
            content()
        }
    }
}

/**
 * A speed limit as the road shows it: the number in a red ring, dashed for an estimate. Like
 * the speed readout it is a gauge of a fixed size, so its digits do not grow with the font
 * setting.
 */
@Composable
internal fun LimitSign(
    number: String,
    estimated: Boolean = false,
    spoken: String? = null,
) {
    val digits = with(LocalDensity.current) { (if (estimated) ESTIMATE_DIGITS else LIMIT_DIGITS).toSp() }
    val ring =
        if (estimated) {
            Modifier.drawBehind {
                val width = LIMIT_RING.toPx()
                val dashes = PathEffect.dashPathEffect(floatArrayOf(RING_DASH.toPx(), RING_GAP.toPx()))
                drawCircle(SIGN_RED, radius = (size.minDimension - width) / 2, style = Stroke(width, pathEffect = dashes))
            }
        } else {
            Modifier.border(LIMIT_RING, SIGN_RED, CircleShape)
        }
    val said = if (spoken == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = spoken }
    Box(
        contentAlignment = Alignment.Center,
        modifier = said.size(LIMIT_SIGN).background(Color.White, CircleShape).then(ring),
    ) {
        Text(number, color = Color.Black, fontSize = digits, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
