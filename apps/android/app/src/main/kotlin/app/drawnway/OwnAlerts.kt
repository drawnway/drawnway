package app.drawnway

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityManager
import app.drawnway.core.DriveState
import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Point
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
import java.time.LocalDate

private const val TAG = "OwnAlerts"

/** The choice of a kind stays this long, then the mark is taken for a hole. */
internal const val OWN_ALERT_CHOICE_MS = 5_000L

/** How long a new mark can be taken back with one tap. */
internal const val OWN_ALERT_UNDO_MS = 10_000L

private const val SAVE_TRIES = 5
private const val SAVE_WAIT_MS = 2_000L

/** A street name read farther than this from the place marked may be of another street. */
private const val SAME_STREET_M = 50.0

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
    /** The road name the map shows and where it was read. Null where it shows none. */
    val onRoad: (String?, Point?) -> Unit = { _, _ -> },
)

/** The holes, bumps and cameras the driver marked: kept on this phone and handed to the core. */
internal class OwnAlerts(
    private val store: OwnAlertStore,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
    /** How long to wait for a tap: longer for who needs longer, as set on the device. */
    private val patience: (Long) -> Long = { it },
    /** The day it is where the phone is, in days since 1970-01-01. */
    private val today: () -> Long = { LocalDate.now().toEpochDay() },
    private val here: () -> DriveState?,
) {
    /** One writer at a time, so the last change is the one that stays. */
    private val disk = io.limitedParallelism(1)

    /** The place of the first tap, while the kind is being chosen. */
    private var tapped: DriveState? = null
    private var tappedStreet: String? = null

    /** The last road name the map showed, and where. */
    private var road: Pair<String, Point>? = null
    private var closing: Job? = null
    private var undoable: Job? = null

    val actions = OwnAlertActions(::begin, ::choose, ::close, ::undo, ::delete, ::deleteAll, ::read, ::write, ::sawRoad)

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

    private fun sawRoad(
        name: String?,
        at: Point?,
    ) {
        road = at?.let { spot -> name?.let { it to spot } }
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
        // The name as it is at the tap: the vehicle goes on while the kind is chosen.
        tappedStreet = tapped?.let { spot -> road?.takeIf { metersBetween(it.second, spot.position) <= SAME_STREET_M }?.first }
        undoable?.cancel()
        // The place is known now: the note of a try before this one would deny the mark.
        state.update { it.copy(markingAlert = true, freshMark = null, note = it.note.takeUnless { note -> note == Note.NoPlaceToMark }) }
        closing =
            scope.launch {
                delay(patience(OWN_ALERT_CHOICE_MS))
                // Nobody chose a kind, or the tap was no mark at all: it is kept, and can be taken back.
                choose(OwnAlertKind.HOLE)
            }
    }

    /** The new mark lies under the vehicle: telling of it is also the way back from a wrong tap. */
    private fun tellOf(mark: OwnAlert) {
        state.update { it.copy(freshMark = mark) }
        undoable =
            scope.launch {
                delay(patience(OWN_ALERT_UNDO_MS))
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
        val street = tappedStreet
        close()
        val placed = ownAlertOf(0uL, kind, spot.position.lat, spot.position.lng, spot.bearingDeg) ?: return
        val mark = placed.labelled(street, today())
        // A file of marks may be read at the same time: the new one is told by the change that added it.
        val before = state.getAndUpdate { it.copy(ownAlerts = added(it.ownAlerts, listOf(mark))) }.ownAlerts
        // None is new when the same one was there already.
        added(before, listOf(mark)).lastOrNull()?.takeIf { new -> before.none { it.id == new.id } }?.let(::tellOf)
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

/**
 * [more] after [alerts], each new one with an id of its own and none twice. One there already takes the
 * street and the day it lacks. The oldest go when full.
 */
internal fun added(
    alerts: List<OwnAlert>,
    more: List<OwnAlert>,
): List<OwnAlert> {
    val said = more.associateBy { it.compared() }
    val kept =
        alerts.map { mark ->
            said[mark.compared()]?.let { mark.copy(street = mark.street ?: it.street, madeDay = mark.madeDay ?: it.madeDay) } ?: mark
        }
    val known = alerts.mapTo(HashSet()) { it.compared() }
    var id = alerts.maxOfOrNull { it.id } ?: 0uL
    val new = more.filter { known.add(it.compared()) }.map { it.copy(id = ++id) }
    return (kept + new).takeLast(MAX_OWN_ALERTS)
}

/** What tells one mark from another: not its id, and not what the list says of it. */
private fun OwnAlert.compared(): OwnAlert = copy(id = 0uL, street = null, madeDay = null)

/** The time for a tap that the accessibility settings of the device ask for, never less than given. */
internal fun patienceOf(context: Context): (Long) -> Long =
    { ms ->
        val manager = context.getSystemService(AccessibilityManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && manager != null) {
            manager.getRecommendedTimeoutMillis(ms.toInt(), AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()
        } else {
            ms
        }
    }
