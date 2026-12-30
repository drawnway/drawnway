package app.drawnway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.drawnway.R
import kotlinx.coroutines.delay

/** Where the guide leads: to the pictures of the opening, and to a page of the menu. */
internal class HowToWays(
    /** The demo trip on a route that comes with the app. */
    val demo: () -> Unit,
    val tour: () -> Unit,
    val open: (SettingsPage) -> Unit,
)

/** The guide over the whole screen: what the driver wants to do, found by its words or by its moment. */
@Composable
internal fun HowToDialog(
    /** Only what is set there, or everything with none. */
    page: SettingsPage?,
    ways: HowToWays,
    onDismiss: () -> Unit,
) {
    PageDialog(onDismiss) { close ->
        Column(Modifier.imePadding()) {
            val title = page?.let { stringResource(it.label) } ?: stringResource(R.string.howto_how)
            PageTitle(title, onBack = close)
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Subjects(page, ways)
            }
        }
    }
}

/** One subject of the guide alone, opened from beside the choice it explains. */
@Composable
internal fun HowToSubjectDialog(
    subject: HowTo,
    onDismiss: () -> Unit,
) {
    PageDialog(onDismiss) { close ->
        Column {
            PageTitle(stringResource(subject.title), onBack = close)
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) { Explained(subject, onOpen = null) }
        }
    }
}

@Composable
private fun Subjects(
    page: SettingsPage?,
    ways: HowToWays,
) {
    val all = howTosOf(page)
    var query by rememberSaveable { mutableStateOf("") }
    // A page with one subject has nothing to choose from.
    var open by rememberSaveable { mutableStateOf(all.singleOrNull()) }
    val resources = LocalResources.current
    val found =
        remember(query, all, resources) {
            all.about(query) { resources.getString(it.title) + ' ' + resources.getString(it.text, *it.names(resources::getString)) }
        }
    if (page == null) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(QUERY_CHARS) },
            label = { Text(stringResource(R.string.howto_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (page == null && query.isBlank()) {
        Button(onClick = ways.demo, modifier = Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.sample_trip))
        }
    }
    if (found.isEmpty()) Text(stringResource(R.string.howto_none), Modifier.padding(vertical = 24.dp))
    for ((group, subjects) in found.groupBy { it.group }) {
        if (page == null) GroupTitle(stringResource(group.title), margin = 0.dp)
        for (subject in subjects) {
            Subject(subject, open == subject, onTap = { open = subject.takeIf { it != open } }, onOpen = ways.open.takeIf { page == null })
        }
    }
    if (page == null && query.isBlank()) {
        OutlinedButton(onClick = ways.tour, modifier = Modifier.padding(top = 24.dp).fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.howto_tour))
        }
    }
}

private fun HowTo.names(read: (Int) -> String): Array<String> = controls.map(read).toTypedArray()

@Composable
private fun Subject(
    subject: HowTo,
    open: Boolean,
    onTap: () -> Unit,
    onOpen: ((SettingsPage) -> Unit)?,
) {
    val state = stringResource(if (open) R.string.folder_open else R.string.folder_closed)
    val asker = remember { BringIntoViewRequester() }
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        // The subject above it may be closing, which moves this one up as it opens.
        delay(REVEALED_MS)
        asker.bringIntoView()
    }
    Column(Modifier.bringIntoViewRequester(asker)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(role = Role.Button, onClick = onTap)
                    .semantics { stateDescription = state }
                    .heightIn(min = 56.dp),
        ) {
            Text(stringResource(subject.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OpenChevron(open)
        }
        Reveal(open) { Explained(subject, onOpen) }
    }
}

@Composable
private fun Explained(
    subject: HowTo,
    onOpen: ((SettingsPage) -> Unit)?,
) {
    val resources = LocalResources.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 20.dp)) {
        subject.picture?.let { picture ->
            GuideArt(
                picture,
                active = true,
                Modifier
                    .widthIn(max = PICTURE_WIDTH)
                    .fillMaxWidth()
                    .aspectRatio(ART_RATIO)
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.background),
            )
        }
        // A line each, with room between them: one step is read at a time.
        for (step in stringResource(subject.text, *subject.names(resources::getString)).lines()) {
            Text(step, style = MaterialTheme.typography.bodyLarge)
        }
        when (subject) {
            HowTo.Signs -> SignLegend()
            HowTo.Ways -> RouteKinds()
            else -> Unit
        }
        val page = subject.page
        if (page != null && onOpen != null) {
            OutlinedButton(onClick = { onOpen(page) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.howto_go, stringResource(page.label)))
            }
        }
    }
}

private const val QUERY_CHARS = 60

/** After what opens has opened. */
private const val REVEALED_MS = 280L
private val PICTURE_WIDTH = 420.dp
