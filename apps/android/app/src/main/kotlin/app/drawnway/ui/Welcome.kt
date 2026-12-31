package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.AppLanguage
import app.drawnway.PreferenceStore
import app.drawnway.R

/**
 * The version of the terms and of the privacy notice the driver agrees to before the first trip.
 * Raise it, with `legal_effective_date`, when what they say changes in a way that matters:
 * everyone is then asked again.
 */
internal const val TERMS_VERSION = 4

/** What stands between a new driver and the map. */
internal enum class WelcomeStep { Terms, Lookups, Tour }

/** Whether nothing else of the app may be used, or ask anything of a service, before this step. */
internal fun WelcomeStep?.blocksTheApp(): Boolean = this == WelcomeStep.Terms || this == WelcomeStep.Lookups

/** The next thing to show before the map, or null when there is nothing left. */
internal fun welcomeStep(
    acceptedTerms: Int,
    lookupsAsked: Boolean,
    tourSeen: Boolean,
    currentTerms: Int = TERMS_VERSION,
): WelcomeStep? =
    when {
        acceptedTerms < currentTerms -> WelcomeStep.Terms
        !lookupsAsked -> WelcomeStep.Lookups
        !tourSeen -> WelcomeStep.Tour
        else -> null
    }

/** Where the driver is in the first run, kept across restarts. */
internal class WelcomeState(
    private val store: PreferenceStore,
    private val wallClock: () -> Long,
) {
    var step by mutableStateOf(next())
        private set

    /** The first time the tour is seen to its end. Later it is there to be looked at again. */
    val tourRequired get() = !store.tourSeen

    private fun next() = welcomeStep(store.termsAccepted, store.lookupsAsked, store.tourSeen)

    fun accept() {
        store.acceptTerms(TERMS_VERSION, wallClock())
        step = next()
    }

    /** The driver answered about online lookups. The answer itself is a preference of the session. */
    fun lookupsAnswered() {
        store.lookupsAsked = true
        step = next()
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
    val open = {
        val store = PreferenceStore(context)
        store.settleTour(usedBefore(context.filesDir))
        WelcomeState(store, System::currentTimeMillis)
    }
    // A tour asked for from the menu goes on when the screen is rebuilt, as for another language.
    val saver =
        Saver<WelcomeState, Boolean>(
            save = { it.step == WelcomeStep.Tour },
            restore = { touring -> open().apply { if (touring) learn() } },
        )
    return rememberSaveable(context, saver = saver) { open() }
}

/**
 * The first run: the terms, which must be agreed to, the choice about online lookups, then a
 * short tour of why this app, which is seen to its end once.
 * It fills the screen and takes every touch, so it can also be shown over the app.
 */
@Composable
internal fun Welcome(
    step: WelcomeStep,
    welcome: WelcomeState,
    language: AppLanguage?,
    onLanguage: (AppLanguage?) -> Unit,
    onOpenRoute: () -> Unit = {},
    onDemo: () -> Unit = {},
    onLookups: (Boolean) -> Unit = {},
) {
    Surface(Modifier.fillMaxSize()) {
        when (step) {
            WelcomeStep.Terms -> {
                Page { Terms(language, onLanguage, welcome::accept) }
            }

            WelcomeStep.Lookups -> {
                Page {
                    Lookups { allowed ->
                        onLookups(allowed)
                        welcome.lookupsAnswered()
                    }
                }
            }

            WelcomeStep.Tour -> {
                Guide(
                    required = welcome.tourRequired,
                    onDone = welcome::endTour,
                    onOpenRoute = {
                        welcome.endTour()
                        onOpenRoute()
                    },
                    onDemo = {
                        welcome.endTour()
                        onDemo()
                    },
                )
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
    var reading by rememberSaveable { mutableStateOf<LegalText?>(null) }
    Title(stringResource(R.string.first_title))
    Line(R.string.first_road)
    Line(R.string.first_signs, bold = true)
    Line(R.string.first_route, bold = true)
    Line(R.string.first_cameras, bold = true)
    Line(R.string.first_liability, bold = true)
    Line(R.string.first_data)
    OtherButton(stringResource(R.string.first_read_terms)) { reading = LegalText.Terms }
    OtherButton(stringResource(R.string.first_read_privacy)) { reading = LegalText.Privacy }
    BigButton(stringResource(R.string.first_agree), onAccept)
    reading?.let { LegalDialog(it, onDismiss = { reading = null }) }
}

/** Asked before any route line is sent. Both answers look alike and neither is chosen already. */
@Composable
private fun Lookups(onAnswer: (Boolean) -> Unit) {
    Title(stringResource(R.string.lookups_title))
    Line(R.string.lookups_body)
    Line(R.string.lookups_after)
    OtherButton(stringResource(R.string.lookups_allow)) { onAnswer(true) }
    OtherButton(stringResource(R.string.lookups_not_now)) { onAnswer(false) }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        content = content,
    )
}

@Composable
private fun Line(
    id: Int,
    bold: Boolean = false,
) {
    Text(stringResource(id), style = MaterialTheme.typography.bodyLarge, fontWeight = if (bold) FontWeight.Bold else null)
}

@Composable
private fun OtherButton(
    label: String,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(label, fontSize = 18.sp) }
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
