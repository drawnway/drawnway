package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val STORE = "parked"
private const val KEY = "at"

/**
 * Where the vehicle was left: the place the last trip arrived at. Kept on the device only, and
 * until the driver clears it or arrives somewhere else.
 */
internal class ParkedCar(
    context: Context,
    private val state: MutableStateFlow<UiState>,
) {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    fun load() {
        val at = decodeTripPlace(store.getString(KEY, null), name = null)?.point
        state.update { it.copy(parked = at) }
    }

    /**
     * A trip arrived: where it ended is where the vehicle is left. The last position is that of
     * the arrival or, when the arrival came with none, the one before it. A demo leaves the
     * vehicle nowhere.
     */
    fun arrived(
        demo: Boolean,
        at: DriveState?,
        before: DriveState?,
    ) {
        if (!demo) (at ?: before)?.position?.let(::set)
    }

    /** Remembers where the vehicle is, or forgets it with null. */
    fun set(at: Point?) {
        store.edit { if (at == null) remove(KEY) else putString(KEY, encodeTripPlace(at)) }
        state.update { it.copy(parked = at) }
    }
}

/**
 * The points marked on the map: those of the route that is open or, with none, the place on
 * screen and where the vehicle was left.
 */
internal fun UiState.pointsOnMap(): List<Point> = route?.places ?: listOfNotNull(place?.point, parked).distinct()
