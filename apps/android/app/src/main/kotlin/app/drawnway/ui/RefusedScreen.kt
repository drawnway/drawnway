package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.RefusedKind
import app.drawnway.RefusedListEditor
import app.drawnway.RefusedMessage
import app.drawnway.RefusedScreen
import app.drawnway.UiState
import kotlinx.coroutines.delay

private const val APP_STATE = "app"
private const val NOTICE_MS = 10_000L

/** The screen of the list while it is open and no trip is, and [app] otherwise. */
@Composable
internal fun RefusedOr(
    editor: RefusedListEditor,
    state: UiState,
    /** Another app handed something over: it needs the list out of the way. */
    handedOver: Boolean,
    onAllowPhoneVoice: () -> Unit,
    app: @Composable () -> Unit,
) {
    val kept = rememberSaveableStateHolder()
    val screen by editor.screen.collectAsStateWithLifecycle()
    val handle =
        remember(editor, state.refused) {
            RefusedHandle(state.refused, editor::open, editor::refuseSpot, editor::addArea, editor::addStretch, editor::addStreet)
        }
    val allow by rememberUpdatedState(onAllowPhoneVoice)
    val phoneVoice = remember(state.preferences.phoneVoice) { PhoneVoiceChoice(state.preferences.phoneVoice) { allow() } }
    val driving = state.phase == Phase.Driving
    LaunchedEffect(driving) { if (driving) editor.dismissNotice() }
    LaunchedEffect(handedOver) { if (handedOver) editor.close() }
    LaunchedEffect(editor, state.refusedLost) { if (state.refusedLost) editor.tellLost() }
    CompositionLocalProvider(LocalRefused provides handle, LocalPhoneVoice provides phoneVoice) {
        Box(Modifier.fillMaxSize()) {
            val open = screen?.takeIf { !driving }
            PageSlide(open, depth = { if (it == null) 0 else 1 }, key = { it != null }) { shown ->
                if (shown == null) {
                    kept.SaveableStateProvider(APP_STATE, app)
                } else {
                    CompositionLocalProvider(LocalUnits provides state.preferences.unitsInUse) {
                        RefusedScreens(editor, shown, state)
                    }
                }
            }
            // Over the controls of a trip there is no room for it.
            if (!driving) NoticeBar(editor, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun RefusedScreens(
    editor: RefusedListEditor,
    screen: RefusedScreen,
    state: UiState,
) {
    BackHandler(onBack = editor::back)
    Surface(Modifier.fillMaxSize()) {
        PageSlide(screen, RefusedScreen::depth, key = { it::class }) { shown ->
            when (shown) {
                RefusedScreen.Overview -> RefusedOverview(editor, state.refused)
                RefusedScreen.Search -> RefusedStreetSearch(editor)
                is RefusedScreen.Street -> RefusedStreetScreen(editor, state.refused)
                is RefusedScreen.Pick -> RefusedPickScreen(editor, shown.picking)
                is RefusedScreen.Area -> RefusedAreaScreen(editor, shown.draft, state.refused)
            }
        }
    }
}

/** How far from the list a screen is, which says the side it comes from. */
private fun RefusedScreen.depth(): Int =
    when (this) {
        RefusedScreen.Overview -> 0
        RefusedScreen.Search -> 1
        is RefusedScreen.Pick, is RefusedScreen.Area, is RefusedScreen.Street -> 2
    }

/** What became of the last change, with the way to take it back. */
@Composable
private fun NoticeBar(
    editor: RefusedListEditor,
    modifier: Modifier = Modifier,
) {
    val notice = editor.notice.collectAsStateWithLifecycle().value ?: return
    val accessibility = LocalAccessibilityManager.current
    val actionColor = MaterialTheme.colorScheme.inversePrimary
    LaunchedEffect(notice) {
        // Longer for who needs longer, as set on the device.
        val shownFor =
            accessibility?.calculateRecommendedTimeoutMillis(NOTICE_MS, containsText = true, containsControls = true) ?: NOTICE_MS
        delay(shownFor)
        editor.dismissNotice()
    }
    val undoButton: (@Composable () -> Unit)? =
        if (notice.undo == null) {
            null
        } else {
            { TextButton(onClick = editor::undo) { Text(stringResource(R.string.draw_undo), color = actionColor) } }
        }
    Snackbar(
        modifier =
            modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        action = undoButton,
    ) { Text(messageText(notice.message)) }
}

@Composable
private fun messageText(message: RefusedMessage): String =
    when (message) {
        RefusedMessage.NotAList -> {
            stringResource(R.string.refused_share_not_a_list)
        }

        RefusedMessage.Saved -> {
            stringResource(R.string.refused_list_saved)
        }

        RefusedMessage.AlreadyThere -> {
            stringResource(R.string.refused_list_already)
        }

        RefusedMessage.Deleted -> {
            stringResource(R.string.refused_list_deleted)
        }

        RefusedMessage.NotSaved -> {
            stringResource(R.string.refused_list_not_saved)
        }

        RefusedMessage.Lost -> {
            stringResource(R.string.refused_list_lost)
        }

        is RefusedMessage.Full -> {
            val full =
                when (message.kind) {
                    RefusedKind.Street -> R.string.refused_list_full_streets
                    RefusedKind.Spot -> R.string.refused_list_full_spots
                    RefusedKind.Area -> R.string.refused_list_full_areas
                }
            stringResource(full, message.kind.max)
        }
    }
