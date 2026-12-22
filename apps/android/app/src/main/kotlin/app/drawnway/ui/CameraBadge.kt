package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.CameraAhead

/** The speed camera coming up: how far it is and, when the map says it, the speed it enforces. */
@Composable
internal fun CameraBadge(camera: CameraAhead?) {
    if (camera == null) return
    val units = LocalUnits.current
    val distance = camera.distanceM?.let { rememberDistanceText(it) }
    val limit = camera.limitKph?.let { "${shownSpeed(it.toDouble(), units)} ${speedUnit(units)}" }
    val title = stringResource(if (distance == null) R.string.camera_zone else R.string.camera_ahead)
    val spoken = listOfNotNull(title, distance, limit).joinToString(", ")
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_map_camera),
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(28.dp),
            )
            Column {
                Text(distance ?: title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                if (limit != null) Text(limit, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}
