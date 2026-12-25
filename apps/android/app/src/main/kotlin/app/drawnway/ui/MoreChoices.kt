package app.drawnway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** The setting the search led to. Its row comes into view and is marked. */
internal val LocalSought = compositionLocalOf<Setting?> { null }

/** The choices of a [page] few people change, behind one row. They open by themselves for a setting that was searched. */
@Composable
internal fun MoreChoices(
    page: SettingsPage,
    content: @Composable () -> Unit,
) {
    val sought = LocalSought.current
    var open by rememberSaveable(page, sought?.name) { mutableStateOf(sought?.page == page && sought.advanced) }
    val state = stringResource(if (open) R.string.folder_open else R.string.folder_closed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = state }
                .heightIn(min = 56.dp)
                .padding(horizontal = 24.dp),
    ) {
        Text(
            stringResource(R.string.settings_more),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp).rotate(if (open) OPEN_CHEVRON else 0f))
    }
    if (open) content()
}

/** Marks the row called [label] when the search led to it, and brings it into view. */
@Composable
internal fun Modifier.sought(label: String): Modifier {
    val sought = LocalSought.current ?: return this
    if (stringResource(sought.name) != label) return this
    val asker = remember { BringIntoViewRequester() }
    LaunchedEffect(sought) {
        // The page that scrolls has no size before its first frame.
        withFrameNanos {}
        asker.bringIntoView()
    }
    return bringIntoViewRequester(asker).background(MaterialTheme.colorScheme.secondaryContainer)
}
