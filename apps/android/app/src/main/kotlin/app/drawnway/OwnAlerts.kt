package app.drawnway

import android.util.Log
import app.drawnway.core.DriveState
import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val TAG = "OwnAlerts"

/** The choice of a kind stays this long, then the mark is taken for a hole. */
internal const val OWN_ALERT_CHOICE_MS = 5_000L

/** How long a new mark can be taken back with one tap. */
internal const val OWN_ALERT_UNDO_MS = 10_000L

private const val SAVE_TRIES = 5
private const val SAVE_WAIT_MS = 2_000L

/** Runs [save] until it works, a few times at most, each wait twice the one before. */
internal suspend fun triedAgain(save: suspend () -> Boolean): Boolean {
    var wait = SAVE_WAIT_MS
    repeat(SAVE_TRIES - 1) {
        if (save()) return true
        delay(wait)
        wait *= 2
    }
    return save()
}

/** What the screen can ask about the marks. */
class OwnAlertActions(
    /** The first tap: the place of the mark is where the vehicle is now. */
    val begin: () -> Unit = {},
    val choose: (OwnAlertKind) -> Unit = {},
    val cancel: () -> Unit = {},
    /** Takes back the mark just kept. */
    val undo: () -> Unit = {},
    val delete: (ULong) -> Unit = {},
    val deleteAll: () -> Unit = {},
    /** Adds the marks of a GPX file. False for a file that is refused. Call off the main thread. */
    val read: (InputStream) -> Boolean = { false },
    /** Writes the marks as a GPX file. Call off the main thread. */
    val write: (OutputStream) -> Unit = {},
)

/** The holes, bumps and cameras the driver marked: kept on this phone and handed to the core. */
internal class OwnAlerts(
    private val store: OwnAlertStore,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
    private val here: () -> DriveState?,
) {
    /** One writer at a time, so the last change is the one that stays. */
    private val disk = io.limitedParallelism(1)

    /** The place of the first tap, while the kind is being chosen. */
    private var tapped: DriveState? = null
    private var closing: Job? = null
    private var undoable: Job? = null

    val actions = OwnAlertActions(::begin, ::choose, ::close, ::undo, ::delete, ::deleteAll, ::read, ::write)

    /** Reads what is kept, then keeps every change and tells [send] the marks to warn of. */
    fun follow(send: (List<OwnAlert>) -> Unit) {
        scope.launch {
            val kept = withContext(disk) { store.load() }
            // One marked before the file was read stays, after those of the file.
            state.update { it.copy(ownAlerts = added(kept.orEmpty(), it.ownAlerts)) }
            if (kept != null) launch { keep(kept) }
            state
                .map { if (it.preferences.ownAlertsInForce()) it.ownAlerts else emptyList() }
                .distinctUntilChanged()
                .collect { send(it) }
        }
    }

    private suspend fun keep(kept: List<OwnAlert>) {
        // Null while it is not known what the file holds.
        var saved: List<OwnAlert>? = kept
        state.map { it.ownAlerts }.distinctUntilChanged().collectLatest { alerts ->
            if (alerts == saved) return@collectLatest
            saved = null
            val written =
                triedAgain {
                    try {
                        withContext(disk) { store.save(alerts) }
                        true
                    } catch (e: IOException) {
                        Log.w(TAG, "The marked alerts could not be written (${e.javaClass.simpleName})")
                        false
                    }
                }
            if (written) saved = alerts
        }
    }

    private fun begin() {
        // A demo drives where nobody is: nothing of it may stay.
        if (tapped != null || state.value.demo) return
        // The place of a while ago would mark another spot.
        tapped = here()?.takeIf { it.confident && !state.value.signalLost }
        if (tapped == null) {
            state.update { it.copy(note = Note.NoPlaceToMark) }
            return
        }
        undoable?.cancel()
        state.update { it.copy(markingAlert = true, freshMark = null) }
        closing =
            scope.launch {
                delay(OWN_ALERT_CHOICE_MS)
                // Nobody chose a kind, or the tap was no mark at all: it is kept, and can be taken back.
                choose(OwnAlertKind.HOLE)
            }
    }

    /** The new mark lies under the vehicle: telling of it is also the way back from a wrong tap. */
    private fun tellOf(mark: OwnAlert) {
        state.update { it.copy(freshMark = mark) }
        undoable =
            scope.launch {
                delay(OWN_ALERT_UNDO_MS)
                state.update { it.copy(freshMark = null) }
            }
    }

    private fun undo() {
        undoable?.cancel()
        state.value.freshMark?.let { delete(it.id) }
        state.update { it.copy(freshMark = null) }
    }

    private fun choose(kind: OwnAlertKind) {
        val spot = tapped ?: return
        close()
        val mark = ownAlertOf(0uL, kind, spot.position.lat, spot.position.lng, spot.bearingDeg) ?: return
        // A file of marks may be read at the same time: the new one is told by the change that added it.
        val before = state.getAndUpdate { it.copy(ownAlerts = added(it.ownAlerts, listOf(mark))) }.ownAlerts
        // None is new when the same one was there already.
        added(before, listOf(mark)).lastOrNull()?.takeIf { it !in before }?.let(::tellOf)
    }

    private fun close() {
        closing?.cancel()
        closing = null
        tapped = null
        state.update { it.copy(markingAlert = false) }
    }

    private fun delete(id: ULong) = state.update { it.copy(ownAlerts = it.ownAlerts.filterNot { alert -> alert.id == id }) }

    private fun deleteAll() = state.update { it.copy(ownAlerts = emptyList()) }

    private fun read(input: InputStream): Boolean {
        val found =
            try {
                readOwnAlerts(input)
            } catch (e: IOException) {
                Log.w(TAG, "A file of marks could not be read (${e.javaClass.simpleName})")
                null
            } ?: return false
        state.update { it.copy(ownAlerts = added(it.ownAlerts, found)) }
        return true
    }

    private fun write(out: OutputStream) = writeOwnAlerts(state.value.ownAlerts, out)
}

/** The marks are road alerts like the others, so the switch of them all stops them too. */
internal fun Preferences.ownAlertsInForce(): Boolean = roadAlerts && myAlerts

/** [more] after [alerts], each new one with an id of its own and none twice. The oldest go when full. */
internal fun added(
    alerts: List<OwnAlert>,
    more: List<OwnAlert>,
): List<OwnAlert> {
    val known = alerts.mapTo(HashSet()) { it.copy(id = 0uL) }
    var id = alerts.maxOfOrNull { it.id } ?: 0uL
    val new = more.filter { known.add(it.copy(id = 0uL)) }.map { it.copy(id = ++id) }
    return (alerts + new).takeLast(MAX_OWN_ALERTS)
}
