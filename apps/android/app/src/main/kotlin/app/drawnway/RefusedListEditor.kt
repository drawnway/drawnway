package app.drawnway

import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedException
import app.drawnway.core.RefusedPlace
import app.drawnway.core.checkArea
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The screen of the list that is open. */
internal sealed interface RefusedScreen {
    data object Overview : RefusedScreen

    data object Search : RefusedScreen

    data class Street(
        /** Where leaving goes. Null for a stretch started on the map, which goes back there. */
        val before: RefusedScreen?,
    ) : RefusedScreen

    /** Entries looked over before they are shared or added. */
    data class Pick(
        val picking: RefusedPicking,
    ) : RefusedScreen

    data class Area(
        val draft: AreaDraft,
        /** Opened by a long press on the map, so leaving goes back there. */
        val fromMap: Boolean,
    ) : RefusedScreen
}

internal sealed interface RefusedMessage {
    data object Saved : RefusedMessage

    data object AlreadyThere : RefusedMessage

    data object Deleted : RefusedMessage

    data object NotSaved : RefusedMessage

    /** The file opened holds no list. */
    data object NotAList : RefusedMessage

    /** The kept list could not be read. */
    data object Lost : RefusedMessage

    data class Full(
        val kind: RefusedKind,
    ) : RefusedMessage
}

internal data class RefusedNotice(
    val message: RefusedMessage,
    val undo: RefusedUndo? = null,
)

/** What the core says of these corners, or null when they are an area routes go around. */
internal fun nativeAreaProblem(corners: List<Point>): AreaProblem? =
    try {
        if (checkArea(corners)) null else AreaProblem.OnlyTold
    } catch (e: RefusedException) {
        when (e) {
            is RefusedException.CrossesItself -> AreaProblem.CrossesItself
            is RefusedException.AreaTooLarge -> AreaProblem.TooLarge
            else -> AreaProblem.Other
        }
    }

/**
 * The screens of the list of refused places and what they change in it. Nothing here is logged:
 * the places are private. Used from the main thread.
 */
internal class RefusedListEditor(
    scope: CoroutineScope,
    private val entries: () -> List<RefusedEntry>,
    /** Keeps a changed list. False when the core does not take it. */
    private val save: (List<RefusedEntry>) -> Boolean,
    streets: RefusedStreets,
    private val check: (List<Point>) -> AreaProblem? = ::nativeAreaProblem,
) {
    private val _screen = MutableStateFlow<RefusedScreen?>(null)

    /** Null while the list is closed. */
    val screen = _screen.asStateFlow()

    private val _notice = MutableStateFlow<RefusedNotice?>(null)
    val notice = _notice.asStateFlow()

    val search = StreetSearch(scope, streets)
    val street =
        StreetPicker(scope, streets, ::add) {
            if (_screen.value == RefusedScreen.Street(before = null)) close() else open()
        }

    val sharing = RefusedSharing(entries, save, { _screen.value = it }) { _notice.value = RefusedNotice(it) }

    private var toldLost = false

    /** Says once that the kept list could not be read. */
    fun tellLost() {
        if (!toldLost) _notice.value = RefusedNotice(RefusedMessage.Lost)
        toldLost = true
    }

    fun open() {
        _screen.value = RefusedScreen.Overview
    }

    fun close() {
        street.close()
        _screen.value = null
    }

    fun back() {
        when (val now = _screen.value) {
            is RefusedScreen.Street -> {
                street.close()
                _screen.value = now.before
            }

            RefusedScreen.Search, is RefusedScreen.Pick -> {
                open()
            }

            is RefusedScreen.Area -> {
                if (now.fromMap) close() else open()
            }

            RefusedScreen.Overview, null -> {
                close()
            }
        }
    }

    /** The search for a street to add, looking for [name] at once when there is one. */
    fun addStreet(name: String = "") {
        if (!hasRoom(RefusedKind.Street)) return
        search.write(name)
        _screen.value = RefusedScreen.Search
        search.look()
    }

    fun pickStreet(found: FoundPlace) {
        street.open(found)
        _screen.value = RefusedScreen.Street(before = RefusedScreen.Search)
    }

    /** Marks a stretch of any road on the map: with [at], one that starts there. */
    fun addStretch(
        at: Point? = null,
        name: String? = null,
    ) {
        if (!hasRoom(RefusedKind.Street)) return
        street.openRoad(at, name)
        _screen.value = RefusedScreen.Street(before = RefusedScreen.Overview.takeIf { at == null })
    }

    /** Draws a new area: with [at], a circle there to start from. */
    fun addArea(at: Point?) {
        if (!hasRoom(RefusedKind.Area)) return
        val draft = if (at == null) AreaDraft() else AreaDraft(AreaShape.Circle, center = at)
        _screen.value = RefusedScreen.Area(draft, fromMap = at != null)
    }

    fun drawArea(change: (AreaDraft) -> AreaDraft) {
        val now = _screen.value as? RefusedScreen.Area ?: return
        _screen.value = now.copy(draft = change(now.draft))
    }

    /** Null while there are too few corners to tell. */
    fun areaProblem(draft: AreaDraft): AreaProblem? = draft.polygon().takeIf { it.size >= MIN_CORNERS }?.let(check)

    fun saveArea() {
        val now = _screen.value as? RefusedScreen.Area ?: return
        val corners = now.draft.polygon()
        if (corners.size < MIN_CORNERS || check(corners)?.canBeSaved == false) return
        if (add(RefusedPlace.Area(corners), null)) back()
    }

    /** Keeps a spot at once. It can be undone. */
    fun refuseSpot(
        at: Point,
        name: String?,
    ) {
        add(RefusedPlace.Spot(at), name)
    }

    /** Changes the entry [id], and no other. */
    fun edit(
        id: UInt,
        how: (RefusedEntry) -> RefusedEntry,
    ) {
        change(entries().map { if (it.id == id) how(it) else it })
    }

    fun rename(
        id: UInt,
        name: String,
    ) {
        val clean = wholeText(name.trim(), MAX_REFUSED_NAME).takeIf { it.isNotEmpty() }
        edit(id) { it.copy(name = clean) }
    }

    fun delete(id: UInt) {
        val before = entries()
        val index = before.indexOfFirst { it.id == id }
        if (index < 0) return
        if (change(before.filterNot { it.id == id })) {
            _notice.value = RefusedNotice(RefusedMessage.Deleted, RefusedUndo.Deleted(before[index], index))
        }
    }

    fun undo() {
        val undo = _notice.value?.undo ?: return
        _notice.value = null
        change(entries().undone(undo))
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private fun hasRoom(kind: RefusedKind): Boolean {
        val room = !entries().isFull(kind)
        if (!room) _notice.value = RefusedNotice(RefusedMessage.Full(kind))
        return room
    }

    private fun change(changed: List<RefusedEntry>): Boolean {
        val kept = save(changed)
        if (!kept) _notice.value = RefusedNotice(RefusedMessage.NotSaved)
        return kept
    }

    /** True when the place is on the list after this. */
    private fun add(
        place: RefusedPlace,
        name: String?,
    ): Boolean {
        val before = entries()
        return when (val addition = before.adding(place, name)) {
            is Addition.Added -> {
                change(addition.entries).also { kept ->
                    if (kept) {
                        // The id is the one the core gave.
                        val new = entries().firstOrNull { entry -> before.none { it.id == entry.id } }
                        _notice.value = RefusedNotice(RefusedMessage.Saved, new?.let { RefusedUndo.Added(it.id) })
                    }
                }
            }

            is Addition.SwitchedOn -> {
                change(addition.entries).also { kept ->
                    if (kept) _notice.value = RefusedNotice(RefusedMessage.Saved, RefusedUndo.SwitchedOn(addition.id))
                }
            }

            Addition.AlreadyThere -> {
                _notice.value = RefusedNotice(RefusedMessage.AlreadyThere)
                true
            }

            is Addition.Full -> {
                _notice.value = RefusedNotice(RefusedMessage.Full(addition.kind))
                false
            }
        }
    }
}
