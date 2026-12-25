package app.drawnway.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.RestState
import app.drawnway.core.OpenState
import app.drawnway.core.RestKind
import app.drawnway.core.RestStop

private val REST_ROW = 72.dp
private const val REST_ROWS = 5

/** The rest areas and toilets ahead, the next one first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RestSheet(
    rest: RestState,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onPick: (RestStop, String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        ) {
            Text(stringResource(R.string.rest_ahead), style = MaterialTheme.typography.titleLarge)
            when {
                rest.asking -> {
                    CircularProgressIndicator(Modifier.padding(16.dp))
                }

                rest.failed -> {
                    Text(stringResource(R.string.nearby_failed))
                    Button(onClick = onRetry, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.nearby_retry)) }
                }

                rest.stops.isEmpty() -> {
                    Text(stringResource(R.string.rest_none))
                }

                else -> {
                    LazyColumn(Modifier.heightIn(max = REST_ROW * REST_ROWS)) {
                        items(rest.stops) { RestRow(it, onPick) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RestRow(
    stop: RestStop,
    onPick: (RestStop, String) -> Unit,
) {
    val kind = stringResource(if (stop.kind == RestKind.REST_AREA) R.string.rest_area else R.string.rest_toilets)
    val open =
        when (stop.open) {
            OpenState.OPEN -> stringResource(R.string.place_open)
            OpenState.CLOSED -> stringResource(R.string.place_closed)
            OpenState.UNKNOWN -> null
        }
    val name = stop.name ?: kind
    val row = Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(stop, name) }.heightIn(min = REST_ROW)
    Column(verticalArrangement = Arrangement.Center, modifier = row) {
        Text(name, style = MaterialTheme.typography.titleMedium)
        Text(
            text = listOfNotNull(rememberDistanceText(stop.distanceM), kind.takeIf { stop.name != null }, open).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
