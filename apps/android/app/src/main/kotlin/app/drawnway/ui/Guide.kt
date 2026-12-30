package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import kotlinx.coroutines.launch

private val TARGET = 56.dp
private val DOT = 8.dp
private val CURRENT_DOT = 14.dp
private val ART_MAX_WIDTH = 420.dp
private val WORDS_MAX_WIDTH = 600.dp

/**
 * The tour of the app, one step to a page. A swipe or the buttons move between pages. Page
 * animations follow the system's animation scale, as all Compose animations do.
 */
@Composable
internal fun Guide(
    /** Whether every step must be seen before the app is reached. */
    required: Boolean,
    onDone: () -> Unit,
    onOpenRoute: () -> Unit,
    onDemo: () -> Unit,
) {
    val pages = TOUR
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val go: (Int) -> Unit = { page -> scope.launch { pager.animateScrollToPage(page) } }
    // The target and not the current page, so that two quick taps move two steps.
    val back = { go(previousStep(pager.targetPage)) }
    // On the first step of a required tour, back leaves the app as usual, and the tour waits for the next time.
    BackHandler(enabled = pager.targetPage > 0 || !required) { if (pager.targetPage == 0) onDone() else back() }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp, vertical = 12.dp)) {
        // Its room is kept while it is not there, so the pages do not jump when it comes.
        Box(Modifier.align(Alignment.End).height(TARGET)) {
            if (mayLeaveTour(pager.currentPage, pages.size, required)) {
                TextButton(onClick = onDone, modifier = Modifier.heightIn(min = TARGET)) {
                    Text(stringResource(if (pager.currentPage == pages.lastIndex) R.string.tour_done else R.string.tour_skip))
                }
            }
        }
        HorizontalPager(state = pager, pageSpacing = 24.dp, modifier = Modifier.weight(1f)) {
            PageView(pages[it], active = it == pager.settledPage)
        }
        PageDots(pager.currentPage, pages.size, stringResource(pages[pager.currentPage].title))
        GuideButtons(
            first = pager.currentPage == 0,
            last = pager.currentPage == pages.lastIndex,
            onBack = back,
            onNext = { go(stepAhead(pager.settledPage, pager.targetPage, pages.size, required)) },
            onOpenRoute = onOpenRoute,
            onDemo = onDemo,
        )
    }
}

/** The picture over the text, or beside it in a window wider than it is tall. */
@Composable
private fun PageView(
    page: GuidePage,
    active: Boolean,
) {
    if (page == GuidePage.Why) {
        WhyPage(active) { Words(page) }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Picture(page, active) }
                Words(page, Modifier.weight(1f).verticalScroll(rememberScrollState()))
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                Picture(page, active)
                Words(page, Modifier.widthIn(max = WORDS_MAX_WIDTH).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Picture(
    page: GuidePage,
    active: Boolean,
) {
    GuideArt(
        page,
        active,
        Modifier
            .widthIn(max = ART_MAX_WIDTH)
            .fillMaxWidth()
            .aspectRatio(ART_RATIO)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.background),
    )
}

@Composable
private fun Words(
    page: GuidePage,
    modifier: Modifier = Modifier,
) {
    val control = page.control?.let { stringResource(it) }.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier) {
        Text(
            stringResource(page.title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(page.text, control), style = MaterialTheme.typography.bodyLarge)
        page.tap?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Where in the tour this is. The current dot is larger, so color is not the only sign. */
@Composable
private fun PageDots(
    current: Int,
    count: Int,
    title: String,
) {
    val position = stringResource(R.string.tour_step, current + 1, count, title)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                // Said by a screen reader each time the page changes.
                .clearAndSetSemantics {
                    contentDescription = position
                    liveRegion = LiveRegionMode.Polite
                },
    ) {
        repeat(count) { index ->
            val here = index == current
            val color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            Box(Modifier.size(if (here) CURRENT_DOT else DOT).background(color, CircleShape))
        }
    }
}

/** The buttons wrap onto a second line rather than shrink, for large text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideButtons(
    first: Boolean,
    last: Boolean,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onOpenRoute: () -> Unit,
    onDemo: () -> Unit,
) {
    val size = Modifier.heightIn(min = TARGET).widthIn(min = 112.dp)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedButton(onClick = onBack, enabled = !first, modifier = size) { Text(stringResource(R.string.back)) }
        if (last) {
            OutlinedButton(onClick = onOpenRoute, modifier = size) { Text(stringResource(R.string.open_route)) }
            Button(onClick = onDemo, modifier = size) { Text(stringResource(R.string.sample_trip)) }
        } else {
            Button(onClick = onNext, modifier = size) { Text(stringResource(R.string.tour_next)) }
        }
    }
}
