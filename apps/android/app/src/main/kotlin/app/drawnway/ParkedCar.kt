package app.drawnway

import android.content.Context
import android.media.AudioManager
import androidx.core.content.edit
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val STORE = "parked"
private const val KEY = "at"

/** Driven this far, the vehicle is no longer where it was left. */
private const val LEFT_AFTER_M = 300.0

/**
 * Where the vehicle is left by a trip that arrived: at the position the core took for the
 * arrival, which it keeps in the sum of the trip, or, should that be missing, at the last one
 * shown. A demo leaves the vehicle nowhere, so what was kept stays. An arrival with no
 * position at all says the vehicle moved and not where to, so nothing is kept. When the car's
 * sound told where it was [left], on the way to a place reached on foot, that is the answer.
 */
internal fun parkedAfterArrival(
    kept: Point?,
    demo: Boolean,
    at: Point?,
    before: Point?,
    left: Point? = null,
): Point? = if (demo) kept else left ?: at ?: before

/**
 * Where the vehicle is left by a trip stopped before it arrived. One that really moved took
 * the vehicle away from where it was kept, and nobody knows where it stands now. A trip back
 * to the parked vehicle is made without it, and a demo moves nothing. Where the car's sound
 * told that it was [left] is known, whatever the trip was for.
 */
internal fun parkedAfterStop(
    kept: Point?,
    demo: Boolean,
    goingTo: Point?,
    drivenM: Double,
    left: Point? = null,
): Point? {
    val toTheCar = kept != null && goingTo == kept
    return when {
        demo -> kept
        left != null -> left
        toTheCar || drivenM < LEFT_AFTER_M -> kept
        else -> null
    }
}

/**
 * What is offered as the parking place after a trip stopped on the way: where the vehicle was
 * [lastSeen], when nothing else tells where it stands. Stopping can also mean driving on with no guide.
 */
internal fun parkingToOffer(
    demo: Boolean,
    drivenM: Double,
    parked: Point?,
    lastSeen: Point?,
): Point? = lastSeen.takeIf { !demo && parked == null && drivenM >= LEFT_AFTER_M }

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

    /** Where this trip left the vehicle, when the car's sound tells. */
    val left = CarLeft()
    private val sound = CarSound(appContext.getSystemService(AudioManager::class.java), left)

    /** While positions are asked for, which is a trip that is no demo. On the main thread. */
    fun watch(on: Boolean) = if (on) sound.start() else sound.stop()

    fun load() {
        val at = decodeTripPlace(store.getString(KEY, null), name = null)?.point
        state.update { it.copy(parked = at) }
    }

    /** A trip arrived: where it ended is where the vehicle is left. */
    fun arrived(
        demo: Boolean,
        at: Point?,
        before: Point?,
        left: Point?,
    ) = keep(parkedAfterArrival(state.value.parked, demo, at, before, left))

    /** A trip was stopped on the way, after [drivenM] and on its way to [goingTo]. */
    fun stopped(
        demo: Boolean,
        goingTo: Point?,
        drivenM: Double,
        left: Point?,
        lastSeen: Point?,
    ) {
        keep(parkedAfterStop(state.value.parked, demo, goingTo, drivenM, left))
        state.update { it.copy(parkHere = parkingToOffer(demo, drivenM, it.parked, lastSeen)) }
    }

    /** The answer to the offer of [parkingToOffer]. */
    fun answer(here: Boolean) = if (here) set(state.value.parkHere) else state.update { it.copy(parkHere = null) }

    private fun keep(at: Point?) {
        if (at != state.value.parked) set(at)
    }

    /** Remembers where the vehicle is, or forgets it with null. */
    fun set(at: Point?) {
        store.edit { if (at == null) remove(KEY) else putString(KEY, encodeTripPlace(at)) }
        state.update { it.copy(parked = at, parkHere = null) }
    }
}

/**
 * The points marked on the map: those of the route that is open or, with none, the place on
 * screen, where the vehicle was left and where the tracker saw it.
 */
internal fun UiState.pointsOnMap(): List<Point> =
    route?.let { open -> open.places + open.notes.map { it.point } + parkingArea().take(1) }
        ?: (listOfNotNull(place?.point, parked, tracker.car?.point) + plan.pins()).distinct()
