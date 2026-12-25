package app.drawnway.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** A question mark that opens the guide on [subject], beside a choice whose name does not explain it. */
@Composable
internal fun HelpMark(
    subject: HowTo,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable(subject) { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = modifier.size(48.dp)) {
        Icon(
            painterResource(R.drawable.ic_help),
            contentDescription = stringResource(R.string.howto_explain, stringResource(subject.title)),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
    if (open) HowToSubjectDialog(subject) { open = false }
}

/** The title of a group of choices, with the guide on them beside it. */
@Composable
internal fun GroupTitleWithHelp(
    text: String,
    subject: HowTo,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(end = 12.dp)) {
        GroupTitle(text, Modifier.weight(1f))
        HelpMark(subject)
    }
}
