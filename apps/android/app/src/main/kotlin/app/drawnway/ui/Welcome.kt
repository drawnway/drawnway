package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.AppLanguage
import app.drawnway.PreferenceStore
import app.drawnway.R

/**
 * The terms the driver agrees to before the first trip. Raise it when what they say changes in
 * a way that matters: everyone is then asked again.
 */
internal const val TERMS_VERSION = 1

/** What stands between a new driver and the map. */
internal enum class WelcomeStep { Terms, Tour }

/** The next thing to show before the map, or null when there is nothing left. */
internal fun welcomeStep(
    acceptedTerms: Int,
    tourSeen: Boolean,
    currentTerms: Int = TERMS_VERSION,
): WelcomeStep? =
    when {
        acceptedTerms < currentTerms -> WelcomeStep.Terms
        !tourSeen -> WelcomeStep.Tour
        else -> null
    }

/** Where the driver is in the first run, kept across restarts. */
internal class WelcomeState(
    private val store: PreferenceStore,
    private val wallClock: () -> Long,
) {
    var step by mutableStateOf(welcomeStep(store.termsAccepted, store.tourSeen))
        private set

    fun accept() {
        store.acceptTerms(TERMS_VERSION, wallClock())
        step = welcomeStep(TERMS_VERSION, store.tourSeen)
    }

    fun endTour() {
        store.tourSeen = true
        step = null
    }

    /** Shows the tour again, from the menu. */
    fun learn() {
        step = WelcomeStep.Tour
    }
}

@Composable
internal fun rememberWelcome(): WelcomeState {
    val context = LocalContext.current.applicationContext
    return remember(context) { WelcomeState(PreferenceStore(context), System::currentTimeMillis) }
}

/**
 * The first run: the terms, which must be agreed to, then a short tour that can be skipped.
 * It fills the screen and takes every touch, so it can also be shown over the app.
 */
@Composable
internal fun Welcome(
    step: WelcomeStep,
    welcome: WelcomeState,
    language: AppLanguage?,
    onLanguage: (AppLanguage?) -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
        ) {
            when (step) {
                WelcomeStep.Terms -> Terms(language, onLanguage, welcome::accept)
                WelcomeStep.Tour -> Tour(welcome::endTour)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Terms(
    language: AppLanguage?,
    onLanguage: (AppLanguage?) -> Unit,
    onAccept: () -> Unit,
) {
    // The terms are read in a language the driver knows, so it is chosen here, before them.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = language == null, onClick = { onLanguage(null) }, label = { Text(stringResource(R.string.language_system)) })
        for (choice in AppLanguage.entries) {
            FilterChip(selected = language == choice, onClick = { onLanguage(choice) }, label = { Text(choice.nativeName) })
        }
    }
    Title(stringResource(R.string.terms_title))
    for (line in TERMS) Text(stringResource(line), style = MaterialTheme.typography.bodyLarge)
    BigButton(stringResource(R.string.terms_accept), onAccept)
}

private val TERMS = listOf(R.string.terms_attention, R.string.terms_signs, R.string.terms_warranty, R.string.terms_privacy)

private val TOUR =
    listOf(
        R.string.tour_route_title to R.string.tour_route_text,
        R.string.tour_drive_title to R.string.tour_drive_text,
    )

@Composable
private fun Tour(onDone: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val last = page >= TOUR.lastIndex
    BackHandler(onBack = onDone)
    val (title, text) = TOUR[page.coerceIn(0, TOUR.lastIndex)]
    // The page changes in place, so a screen reader is told what it now says.
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Title(stringResource(title))
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
    }
    BigButton(stringResource(if (last) R.string.tour_done else R.string.tour_next)) { if (last) onDone() else page += 1 }
    if (!last) {
        TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.tour_skip)) }
    }
}

@Composable
private fun Title(text: String) {
    Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun BigButton(
    label: String,
    onClick: () -> Unit,
) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(label, fontSize = 18.sp) }
}
