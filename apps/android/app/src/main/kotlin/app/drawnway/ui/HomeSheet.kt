package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the panel of the first screen takes at rest: the places, the ways to start and the first routes. The rest is the map. */
internal val SHEET_REST = 384.dp

/** The most of a window the panel takes at rest. */
internal const val SHEET_REST_SHARE = 0.5f

/** A flick faster than this, in pixels a second, opens or closes whatever the height. */
private const val FLICK = 900f

/**
 * The panel of the first screen, low at rest and pulled up by hand. [pulledPx] is how far above
 * its rest it is. Used from the main thread only.
 */
@Stable
internal class HomeSheet(
    private val scope: CoroutineScope,
) {
    var pulledPx by mutableFloatStateOf(0f)
        private set

    /** Whether it is up, or on its way there. */
    var open by mutableStateOf(false)
        private set

    /** The most it can be pulled in this window. */
    var rangePx = 0f

    /** What it really takes above its rest: less than it was pulled when it has little to list. */
    var takenPx = 0f
    private var settling: Job? = null

    /** Moves by [up] pixels and gives back how many it took. */
    fun drag(up: Float): Float {
        settling?.cancel()
        val from = if (up < 0) minOf(pulledPx, takenPx.coerceAtLeast(0f)) else pulledPx
        pulledPx = (from + up).coerceIn(0f, rangePx.coerceAtLeast(0f))
        return pulledPx - from
    }

    /** Lets go at a speed [up], in pixels a second: it goes on to the end it was heading for, or to the nearest. */
    fun letGo(up: Float) =
        moveTo(
            if (up > FLICK) {
                true
            } else if (up < -FLICK) {
                false
            } else {
                pulledPx > rangePx / 2
            },
            up,
        )

    fun moveTo(
        up: Boolean,
        speed: Float = 0f,
    ) {
        open = up
        settling?.cancel()
        settling =
            scope.launch {
                animate(pulledPx, if (up) rangePx else 0f, speed, SettleSpec) { value, _ -> pulledPx = value.coerceIn(0f, rangePx) }
            }
    }

    /** At rest with no move, for when the panel is about something else. */
    fun reset() {
        settling?.cancel()
        open = false
        pulledPx = 0f
    }

    /** The list scrolls only once the panel is up, and pulls the panel down once it is at its top. */
    val scroll =
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset = if (available.y < 0 && pulledPx < rangePx) Offset(0f, -drag(-available.y)) else Offset.Zero

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = if (available.y > 0 && source == NestedScrollSource.UserInput) Offset(0f, -drag(-available.y)) else Offset.Zero

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pulledPx <= 0f || pulledPx >= rangePx) return Velocity.Zero
                letGo(-available.y)
                return available
            }
        }
}

/** The panel to pull while the first screen is [shown], or null. Going back lowers it first. */
@Composable
internal fun homeSheet(shown: Boolean): HomeSheet? {
    val scope = rememberCoroutineScope()
    val sheet = remember(scope) { HomeSheet(scope) }
    LaunchedEffect(shown) { if (!shown) sheet.reset() }
    BackHandler(enabled = shown && sheet.open) { sheet.moveTo(up = false) }
    return sheet.takeIf { shown }
}

/** Lets the whole panel be pulled, the list in it too. */
@Composable
internal fun Modifier.pulledBy(sheet: HomeSheet?): Modifier {
    if (sheet == null) return this
    val state = rememberDraggableState { sheet.drag(-it) }
    return draggable(state, Orientation.Vertical, onDragStopped = { sheet.letGo(-it) }).nestedScroll(sheet.scroll)
}

/** The bar that says the panel can be pulled. A tap does the same. */
@Composable
internal fun SheetHandle(sheet: HomeSheet) {
    val label = stringResource(R.string.your_routes)
    val state = stringResource(if (sheet.open) R.string.folder_open else R.string.folder_closed)
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(interactionSource = null, indication = null, role = Role.Button) { sheet.moveTo(!sheet.open) }
                .semantics {
                    contentDescription = label
                    stateDescription = state
                }.height(28.dp),
    ) { Box(Modifier.size(width = 36.dp, height = 4.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape)) }
}

/** What the map keeps under a list: the search on the first screen, and the ways themselves while one is picked. */
internal fun UiState.mapRoom(): Dp =
    when {
        plan.choosing -> CHOOSING_MAP_ROOM
        atHome() -> HOME_MAP_ROOM
        else -> 0.dp
    }

private val CHOOSING_MAP_ROOM = 340.dp
