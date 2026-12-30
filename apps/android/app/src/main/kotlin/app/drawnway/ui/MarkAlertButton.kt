package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.OwnAlertKind

/** What a kind of mark is called on the screen. */
@get:StringRes
internal val OwnAlertKind.label: Int
    get() =
        when (this) {
            OwnAlertKind.HOLE -> R.string.own_alert_hole
            OwnAlertKind.BUMP -> R.string.own_alert_bump
            OwnAlertKind.CAMERA -> R.string.own_alert_camera
        }

/** Says that a mark of this kind was kept, and that a tap takes it back. */
@get:StringRes
private val OwnAlertKind.undo: Int
    get() =
        when (this) {
            OwnAlertKind.HOLE -> R.string.own_alert_undo
            OwnAlertKind.BUMP -> R.string.own_alert_undo_bump
            OwnAlertKind.CAMERA -> R.string.own_alert_undo_camera
        }

/** What the button takes of its corner of the map, the gap over it included. The kinds to choose among are the tallest. */
internal val MARK_ALERT_ROOM = 92.dp

/** One tap marks the place, and three large choices say what is there. */
@Composable
internal fun MarkAlertButton(modifier: Modifier = Modifier) {
    val own = LocalOwnAlerts.current
    if (!own.marks) return
    if (own.fresh != null) {
        Button(
            onClick = own.actions.undo,
            modifier = modifier.heightIn(min = 56.dp).semantics { liveRegion = LiveRegionMode.Polite },
        ) { Text(stringResource(own.fresh.undo)) }
        return
    }
    if (!own.marking) {
        Surface(shape = CircleShape, shadowElevation = 6.dp, modifier = modifier) {
            IconButton(onClick = own.actions.begin, enabled = own.placed, modifier = Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_mark_alert), contentDescription = stringResource(R.string.own_alert_mark))
            }
        }
        return
    }
    BackHandler(onBack = own.actions.cancel)
    BoxWithConstraints(modifier) {
        val kinds = @Composable { one: Modifier ->
            for (kind in OwnAlertKind.entries) {
                Button(onClick = { own.actions.choose(kind) }, modifier = one) {
                    Text(stringResource(kind.label), textAlign = TextAlign.Center)
                }
            }
        }
        // With no width for three side by side their names would break inside a word.
        if (stacks(maxWidth.value, LocalDensity.current.fontScale)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { kinds(Modifier.fillMaxWidth().heightIn(min = 56.dp)) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                kinds(Modifier.weight(1f).heightIn(min = 80.dp))
            }
        }
        Announced(OwnAlertKind.entries.map { stringResource(it.label) }.joinToString(", "))
    }
}
