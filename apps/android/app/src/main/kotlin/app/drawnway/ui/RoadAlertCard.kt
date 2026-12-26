package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.aheadName
import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.DriveNotice
import app.drawnway.core.DriveState
import app.drawnway.core.HazardAhead
import app.drawnway.core.SignStyle
import app.drawnway.core.ZoneAhead
import app.drawnway.hazardShown
import app.drawnway.mapIcon
import app.drawnway.ownAlertShown
import kotlinx.coroutines.flow.StateFlow

private val ALERT_ICON = 44.dp

/** What closing a notice does. The core keeps it closed, so it is closed wherever the trip is shown. */
internal val LocalCloseNotice = staticCompositionLocalOf<(DriveNotice) -> Unit> { {} }

/**
 * What the road has ahead that the driver should know of now, shown over the map under the
 * turn: it is about the road, so it sits with the road and not among the trip's numbers.
 * One shape for every such notice: what it is, how far, and the sign that goes with it.
 */
@Composable
internal fun PointAlertCard(drive: StateFlow<DriveState?>) {
    val state = drive.collectAsStateWithLifecycle().value ?: return
    val hazard = hazardShown(state.camera, state.hazard)
    val close = LocalCloseNotice.current
    // One card at a time, for what comes first. The next one takes its place once it is passed.
    val own = ownAlertShown(state.camera, state.own)
    when {
        hazard != null && hazard.distanceM <= (own?.distanceM ?: Double.POSITIVE_INFINITY) -> {
            HazardCard(hazard) {
                close(DriveNotice.HAZARD)
            }
        }

        own != null -> {
            OwnAlertCard(own)
        }

        else -> {
            state.camera?.let { camera -> CameraCard(camera, state.signStyle) { close(DriveNotice.CAMERA) } }
        }
    }
}

/** The stretch of an average speed the vehicle is in. A camera inside it does not hide it: each has a card of its own. */
@Composable
internal fun ZoneAlertCard(drive: StateFlow<DriveState?>) {
    val state = drive.collectAsStateWithLifecycle().value ?: return
    val close = LocalCloseNotice.current
    state.zone?.let { zone -> ZoneCard(zone, state.signStyle) { close(DriveNotice.AVERAGE_ZONE) } }
}

@Composable
private fun CameraCard(
    camera: CameraAhead,
    road: SignStyle?,
    onClose: () -> Unit,
) {
    val units = LocalUnits.current
    val redLight = camera.kind == CameraKind.RED_LIGHT
    val distance = camera.distanceM?.let { rememberDistanceText(it) }
    val title = stringResource(cameraName(camera))
    val limit = limitShown(camera)?.let { shownSpeed(it.toDouble(), units) }
    val spoken = listOfNotNull(title, distance, limit?.let { "$it ${speedUnit(units)}" }).joinToString(", ")
    val icon = if (redLight) R.drawable.ic_map_red_light else R.drawable.ic_map_camera
    NoticeCard(icon, spoken, onClose, announced = rememberSpokenAlert(title, camera.distanceM)) {
        DistanceAndName(distance, title)
        if (limit != null) LimitSign(limit.toString(), road = road)
    }
}

/** What a camera coming up is called. One beside the route is said to be near, and no more. */
@StringRes
internal fun cameraName(camera: CameraAhead): Int =
    when {
        camera.near -> R.string.camera_near
        camera.kind == CameraKind.RED_LIGHT -> R.string.red_light_ahead
        camera.distanceM == null -> R.string.camera_zone
        else -> R.string.camera_ahead
    }

/** The speed a camera enforces, to show with it. A camera near the route may watch another road. */
internal fun limitShown(camera: CameraAhead): UShort? = camera.limitKph.takeUnless { camera.near }

/** A speed bump, a level crossing or a rough stretch coming up: something to slow down for. */
@Composable
private fun HazardCard(
    hazard: HazardAhead,
    onClose: () -> Unit,
) {
    val distance = rememberDistanceText(hazard.distanceM)
    val name = stringResource(hazard.kind.aheadName)
    val title = hazard.lengthM?.let { stringResource(R.string.stretch_length, name, rememberDistanceText(it)) } ?: name
    NoticeCard(hazard.kind.mapIcon, "$title, $distance", onClose, announced = rememberSpokenAlert(name, hazard.distanceM)) {
        DistanceAndName(distance, title)
    }
}

/** The distance large, the name under it. With no distance to give, the name takes its place. */
@Composable
internal fun DistanceAndName(
    /** What is told first and large. Without it the title is. */
    distance: String?,
    title: String,
) {
    Column {
        // Two lines: the name is what tells one warning from another, and it is long at a large font.
        Text(
            distance ?: title,
            fontSize = 28.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Bold,
            maxLines = if (distance == null) 2 else 1,
        )
        if (distance != null) Text(title, fontSize = 16.sp, color = LocalHudColors.current.secondary, maxLines = 2)
    }
}

/** Inside an average speed zone: the average so far beside the limit. */
@Composable
private fun ZoneCard(
    zone: ZoneAhead,
    road: SignStyle?,
    onClose: () -> Unit,
) {
    val units = LocalUnits.current
    val title = stringResource(R.string.zone_title)
    val limit = zone.limitKph?.let { shownSpeed(it.toDouble(), units) }
    val average = zone.averageKph?.let { stringResource(R.string.zone_average, shownSpeed(it, units).toString()) }
    val over = if (zone.over) stringResource(R.string.zone_over) else null
    val spoken = listOfNotNull(title, limit?.let { "$it ${speedUnit(units)}" }, average, over).joinToString(", ")
    NoticeCard(R.drawable.ic_map_zone, spoken, onClose, announced = listOfNotNull(title, over).joinToString(", ")) {
        Column {
            if (average != null) AverageSpeed(average, zone.over)
            Text(title, fontSize = 16.sp, color = LocalHudColors.current.secondary, maxLines = 2)
        }
        if (limit != null) LimitSign(limit.toString(), road = road)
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
internal fun NoticeCard(
    @DrawableRes icon: Int?,
    spoken: String,
    /** Closes the card until what it tells of is behind. */
    onClose: (() -> Unit)? = null,
    /** What a screen reader says by itself: without the distance, or it would speak at every step. */
    announced: String = spoken,
    content: @Composable RowScope.() -> Unit,
) {
    val hud = LocalHudColors.current
    Surface(
        color = hud.surface,
        contentColor = hud.onSurface,
        shape = MaterialTheme.shapes.large,
        shadowElevation = 6.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Announced(announced)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        // On what is read only, so that the button beside it is still found.
                        .clearAndSetSemantics { contentDescription = spoken }
                        .padding(start = 14.dp, end = if (onClose == null) 14.dp else 0.dp, top = 10.dp, bottom = 10.dp),
            ) {
                icon?.let { Icon(painterResource(it), null, Modifier.size(ALERT_ICON), Color.Unspecified) }
                content()
            }
            onClose?.let { CloseCard(it) }
        }
    }
}

/** As large as the other buttons of the drive: it is tapped at the wheel. */
@Composable
private fun CloseCard(onClose: () -> Unit) {
    IconButton(onClick = onClose, modifier = Modifier.size(56.dp)) {
        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close), Modifier.size(24.dp))
    }
}
