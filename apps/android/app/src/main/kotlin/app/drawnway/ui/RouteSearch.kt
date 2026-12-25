package app.drawnway.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** With fewer routes than this the list needs no search. */
internal const val SEARCH_FROM = 6
private const val QUERY_MAX = 60

@Composable
internal fun RouteSearch(
    query: String,
    found: Boolean,
    onQuery: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    // It was just opened by a tap: the next thing is typing.
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = query,
        onValueChange = { onQuery(it.take(QUERY_MAX)) },
        label = { Text(stringResource(R.string.search_routes)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().focusRequester(focus).padding(bottom = 8.dp),
    )
    if (!found) {
        Text(
            stringResource(R.string.search_none),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

/** Opens the search over the list, and puts it away. */
@Composable
internal fun SearchToggle(
    open: Boolean,
    onToggle: () -> Unit,
) {
    IconToggleButton(checked = open, onCheckedChange = { onToggle() }, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(R.drawable.ic_search), contentDescription = stringResource(R.string.search_routes))
    }
}
