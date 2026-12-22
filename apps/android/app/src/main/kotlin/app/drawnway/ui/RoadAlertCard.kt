package app.drawnway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import app.drawnway.core.DriveState
import kotlinx.coroutines.flow.StateFlow

private val ALERT_ICON = 44.dp
private val LIMIT_SIGN = 52.dp
private val LIMIT_RING = 5.dp

/** The red of a speed limit sign, the same on a light map and a dark one. */
private val SIGN_RED = Color(0xFFC62828)

/**
 * What the road has ahead that the driver should know of now, shown over the map under the
 * turn: it is about the road, so it sits with the road and not among the trip's numbers.
 * One shape for every such notice: what it is, how far, and the sign that goes with it.
 */
@Composable
internal fun RoadAlertCard(
    drive: StateFlow<DriveState?>,
    modifier: Modifier = Modifier,
) {
    val camera = drive.collectAsStateWithLifecycle().value?.camera ?: return
    val units = LocalUnits.current
    val distance = camera.distanceM?.let { rememberDistanceText(it) }
    val title = stringResource(if (distance == null) R.string.camera_zone else R.string.camera_ahead)
    val limit = camera.limitKph?.let { shownSpeed(it.toDouble(), units) }
    val spoken = listOfNotNull(title, distance, limit?.let { "$it ${speedUnit(units)}" }).joinToString(", ")
    val hud = LocalHudColors.current
    Surface(
        color = hud.surface,
        contentColor = hud.onSurface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 6.dp,
        modifier =
            modifier.clearAndSetSemantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Icon(painterResource(R.drawable.ic_map_camera), null, Modifier.size(ALERT_ICON), Color.Unspecified)
            Column {
                Text(distance ?: title, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (distance != null) Text(title, fontSize = 16.sp, color = hud.secondary, maxLines = 1)
            }
            if (limit != null) LimitSign(limit.toString())
        }
    }
}

/** A speed limit as the road shows it: the number in a red ring. */
@Composable
private fun LimitSign(number: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(LIMIT_SIGN).background(Color.White, CircleShape).border(LIMIT_RING, SIGN_RED, CircleShape),
    ) {
        Text(number, color = Color.Black, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
