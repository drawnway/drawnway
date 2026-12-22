package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.MAX_AVOIDED_STREETS
import app.drawnway.PlaceSearch
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.RoadPlan
import app.drawnway.core.FoundPlace
import app.drawnway.isSameAs
import kotlinx.coroutines.launch

private const val MAX_STREET_TEXT = 100
private val TOUCH = 48.dp

/** Under the routes of a plan: the streets it stays off, and the way to add one by its name. */
@Composable
internal fun AvoidedStreets(
    plan: RoadPlan,
    busy: Boolean,
    actions: RoadActions,
) {
    val always = LocalAlwaysAvoided.current
    for (street in plan.streets) {
        val still =
            plan.chosen
                ?.stillAlong
                .orEmpty()
                .any { it.street == street.name }
        val kept = always.streets.any(street::isSameAs)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(street.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (still) {
                    Text(
                        stringResource(R.string.avoid_street_still),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            AlwaysChip(
                kept = kept,
                enabled = !busy && (kept || always.streets.size < MAX_AVOIDED_STREETS),
                label = stringResource(R.string.avoid_street_always, street.name),
            ) { if (kept) actions.forgetStreet(street) else actions.keepStreet(street) }
            IconButton(onClick = { actions.allowStreet(street) }, enabled = !busy, modifier = Modifier.size(TOUCH)) {
                Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.avoid_always_remove, street.name))
            }
        }
    }
    if (plan.streets.size < MAX_AVOIDED_STREETS) AvoidStreetButton(busy, actions)
}

@Composable
private fun AvoidStreetButton(
    busy: Boolean,
    actions: RoadActions,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { asking = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = TOUCH)) {
        Text(stringResource(R.string.avoid_street))
    }
    if (asking) {
        StreetDialog(actions.findStreet, onDone = { asking = false }) { street ->
            asking = false
            actions.avoidStreet(street)
        }
    }
}

@Composable
private fun StreetDialog(
    find: suspend (String) -> PlaceSearch,
    onDone: () -> Unit,
    onPick: (FoundPlace) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var search by remember { mutableStateOf<PlaceSearch?>(null) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = !searching && text.isNotBlank()
    val look: () -> Unit = {
        if (ready) {
            searching = true
            scope.launch {
                search = find(text)
                searching = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.avoid_street)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it.take(MAX_STREET_TEXT)
                        search = null
                    },
                    label = { Text(stringResource(R.string.avoid_street_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { look() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                FoundList(search, searching, onPick)
            }
        },
        confirmButton = { TextButton(onClick = look, enabled = ready) { Text(stringResource(R.string.place_search)) } },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}
