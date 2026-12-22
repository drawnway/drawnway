package app.drawnway.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.RouteMap
import app.drawnway.UiState
import app.drawnway.routeMap
import app.drawnway.routeMaps
import kotlin.math.roundToInt

private val TARGET = 56.dp
private const val PERCENT = 100

/** The routes of the list that have a mark for their map. */
@Composable
internal fun rememberRouteMaps(state: UiState): Map<String, RouteMap> =
    remember(state.maps, state.mapRoute, state.mapDownload) { routeMaps(state, System.currentTimeMillis()) }

/** Whether the open route has its map on the device, and the one tap that keeps or renews it. */
@Composable
internal fun RouteMapRow(
    route: LoadedRoute,
    state: UiState,
    onKeep: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val id = route.id ?: return
    if (route.toPlace != null || route.line.isEmpty()) return
    val map = remember(id, state.maps, state.mapRoute, state.mapDownload) { routeMap(id, state, System.currentTimeMillis()) }
    val keep = { onKeep(id) }
    val delete = { onDelete(id) }
    when (map) {
        RouteMap.NotKept -> {
            KeepButton(R.string.offline_keep_route, keep)
        }

        is RouteMap.Downloading -> {
            MapLine(stringResource(R.string.offline_downloading, (map.share * PERCENT).roundToInt()))
        }

        is RouteMap.Kept -> {
            if (map.stale) KeepButton(R.string.offline_refresh, keep) else MapLine(stringResource(R.string.offline_kept))
            DeleteButton(delete)
        }

        is RouteMap.Partly -> {
            val covered = rememberDistanceText(map.coveredMeters)
            MapLine(stringResource(R.string.offline_partly, covered, rememberDistanceText(map.totalMeters)))
            KeepButton(if (map.stale) R.string.offline_refresh else R.string.offline_keep_rest, keep)
            DeleteButton(delete)
        }
    }
}

/** The few words after a route in the list. Nothing for a route with no map kept. */
@Composable
internal fun routeMapMark(map: RouteMap?): String {
    val words =
        when (map) {
            null, RouteMap.NotKept -> {
                return ""
            }

            is RouteMap.Downloading -> {
                stringResource(R.string.offline_downloading, (map.share * PERCENT).roundToInt())
            }

            is RouteMap.Kept -> {
                stringResource(R.string.offline_mark)
            }

            is RouteMap.Partly -> {
                val covered = rememberDistanceText(map.coveredMeters)
                stringResource(R.string.offline_partly, covered, rememberDistanceText(map.totalMeters))
            }
        }
    return " · $words"
}

@Composable
private fun KeepButton(
    label: Int,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(label))
    }
}

@Composable
private fun DeleteButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(R.string.offline_delete_map))
    }
}

@Composable
private fun MapLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
