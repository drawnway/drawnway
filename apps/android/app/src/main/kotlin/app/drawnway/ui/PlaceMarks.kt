package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.core.Point

@StringRes
internal fun PlaceMark.label(): Int =
    when (this) {
        PlaceMark.Home -> R.string.place_home
        PlaceMark.Work -> R.string.place_work
    }

@StringRes
private fun PlaceMark.setLabel(): Int =
    when (this) {
        PlaceMark.Home -> R.string.place_set_home
        PlaceMark.Work -> R.string.place_set_work
    }

@StringRes
private fun PlaceMark.unsetLabel(): Int =
    when (this) {
        PlaceMark.Home -> R.string.place_unset_home
        PlaceMark.Work -> R.string.place_unset_work
    }

/** Home and work on the first screen: one tap makes the place the destination. */
@Composable
internal fun MarkedPlaces(
    marked: List<Pair<PlaceMark, PlacePin>>,
    onGo: (PlacePin) -> Unit,
) {
    if (marked.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for ((mark, place) in marked) {
            val name = stringResource(mark.label())
            val goTo = stringResource(R.string.place_go_to, name)
            FilledTonalButton(
                onClick = { onGo(place) },
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).semantics { contentDescription = goTo },
            ) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** For a saved place: make it home or work, or stop it being so. */
@Composable
internal fun MarkButtons(
    id: String,
    marks: Map<PlaceMark, String>,
    onMark: (PlaceMark, String?) -> Unit,
) {
    for (mark in PlaceMark.entries) {
        val marked = marks[mark] == id
        TextButton(onClick = { onMark(mark, id.takeUnless { marked }) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(if (marked) mark.unsetLabel() else mark.setLabel()))
        }
    }
}

/** Where the vehicle was left: one tap heads back to it, another forgets it. */
@Composable
internal fun ParkedCarRow(
    at: Point,
    onGo: (PlacePin) -> Unit,
    onForget: () -> Unit,
) {
    val name = stringResource(R.string.parked_name)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        FilledTonalButton(onClick = { onGo(PlacePin(at, name)) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.parked_go), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onForget, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.parked_forget)) }
    }
}
