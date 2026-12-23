package app.drawnway

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers

/** Keeps the screens of the list, and what is being drawn on them, while the activity is built again. */
internal class RefusedListViewModel : ViewModel() {
    private var held: Pair<DriveSession, RefusedListEditor>? = null

    fun editorOf(session: DriveSession): RefusedListEditor {
        held?.let { (of, editor) -> if (of === session) return editor }
        val streets =
            NativeRefusedStreets(session.roadService, near = { session.maps.visible?.middleWhenClose() }, compute = Dispatchers.Default)
        val editor =
            RefusedListEditor(
                viewModelScope,
                entries = { session.state.value.refused },
                save = session.avoidedRoads::save,
                streets = streets,
            )
        held = session to editor
        return editor
    }
}
