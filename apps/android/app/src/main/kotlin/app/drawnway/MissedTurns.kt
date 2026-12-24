package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.Core
import app.drawnway.core.Point
import app.drawnway.core.Update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val STORE = "missed_turns"
private const val KEY = "at"
private const val BETWEEN = ";"

/** The core looks at no more than these. */
internal const val MISSED_TURNS_KEPT = 200

/** Two turns this near are one, as the core takes them. */
private const val SAME_TURN_M = 40.0

/** The turns kept with [turn] as the newest. One missed again moves to the front, and the oldest go past the limit. */
internal fun withMissed(
    kept: List<Point>,
    turn: Point,
): List<Point> = (listOf(turn) + kept.filter { metersBetween(it, turn) > SAME_TURN_M }).take(MISSED_TURNS_KEPT)

internal fun encodeTurns(turns: List<Point>): String = turns.joinToString(BETWEEN, transform = ::encodeTripPlace)

/** The turns of a stored text. A piece that names no place is left out. */
internal fun decodeTurns(text: String?): List<Point> =
    text
        .orEmpty()
        .split(BETWEEN)
        .mapNotNull { decodeTripPlace(it, name = null)?.point }
        .take(MISSED_TURNS_KEPT)

/**
 * The turns the driver did not take on earlier trips. Kept on the device only, until the driver
 * wipes them. [onCore] runs a call where the core is used.
 */
internal class MissedTurns(
    context: Context,
    private val state: MutableStateFlow<UiState>,
    private val clock: () -> ULong,
    private val onCore: (Core.() -> Update) -> Unit,
) {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    fun load() {
        val turns = decodeTurns(store.getString(KEY, null))
        state.update { it.copy(missedTurns = turns) }
    }

    /** The driver left the route. The turn they did not take is kept, and [core] told, unless this is off or a demo. */
    fun leftRoute(
        core: Core,
        demo: Boolean,
    ) {
        val turn = core.takeMissedTurn()
        if (turn == null || demo || !state.value.preferences.missedTurns) return
        change { withMissed(it, turn) }
        tell()
    }

    /** The choice may have changed. The core hears of it at once, mid trip too. */
    fun follow(
        before: Preferences,
        after: Preferences,
    ) {
        if (after.missedTurns != before.missedTurns) tell()
    }

    fun forget() {
        change { emptyList() }
        tell()
    }

    private fun tell() = clock().let { now -> onCore { setMissed(state.value, now) } }

    /** One at a time: a turn is missed on the thread of the core, and forgotten from the menu. */
    @Synchronized
    private fun change(how: (List<Point>) -> List<Point>) {
        val turns = how(state.value.missedTurns)
        store.edit { if (turns.isEmpty()) remove(KEY) else putString(KEY, encodeTurns(turns)) }
        state.update { it.copy(missedTurns = turns) }
    }
}

/** Tells the core which turns to speak of earlier: those kept, or none with the choice off. */
internal fun Core.setMissed(
    state: UiState,
    nowMs: ULong,
): Update = setMissedTurns(if (state.preferences.missedTurns) state.missedTurns else emptyList(), nowMs)
