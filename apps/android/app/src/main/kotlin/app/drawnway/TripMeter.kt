package app.drawnway

import android.util.Log
import app.drawnway.core.Battery
import app.drawnway.core.Charger
import app.drawnway.core.ChargerNeeds
import app.drawnway.core.CoreException
import app.drawnway.core.LiveCharge
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import app.drawnway.core.TripCharge
import app.drawnway.core.chargerFits
import app.drawnway.core.roadLegRequest

private const val TAG = "ElectricCar"

/** The charge of one drive, as the core counts it. */
interface TripMeter {
    fun moved(
        at: Point,
        alongM: Double,
        offRoute: Boolean,
    ): LiveCharge?

    fun correct(percent: Double): LiveCharge

    /** Takes the chargers asked for on the way. Null when the answer cannot be read. */
    fun chargers(
        answer: ByteArray,
        needs: ChargerNeeds,
    ): LiveCharge?

    /** Takes the hills and the speeds learned of on the way. What was used until now stays. */
    fun ground(
        heights: RouteHeights?,
        roads: ByteArray?,
    ): LiveCharge?

    fun giveUp(at: Point): LiveCharge?

    /** What this drive tells of the car, with [left] percent at its end. */
    fun ratio(left: Double): Double?

    fun close() {}
}

private class NativeMeter(
    private val trip: TripCharge,
) : TripMeter {
    override fun moved(
        at: Point,
        alongM: Double,
        offRoute: Boolean,
    ): LiveCharge? = orNull { trip.moved(at, alongM, offRoute) }

    override fun correct(percent: Double): LiveCharge = trip.correct(percent)

    override fun chargers(
        answer: ByteArray,
        needs: ChargerNeeds,
    ): LiveCharge? = orNull { trip.chargers(answer, needs) }

    override fun ground(
        heights: RouteHeights?,
        roads: ByteArray?,
    ): LiveCharge? = orNull { trip.ground(heights, roads) }

    override fun giveUp(at: Point): LiveCharge? = orNull { trip.giveUp(at) }

    override fun ratio(left: Double): Double? = trip.ratio(left)

    override fun close() = trip.close()
}

private fun <T> orNull(call: () -> T): T? =
    try {
        call()
    } catch (e: IllegalStateException) {
        Log.i(TAG, "The drive ended while its charge was asked for", e)
        null
    } catch (e: CoreException) {
        // The class only: the message can hold the points asked about.
        Log.w(TAG, "The charge cannot be told (${e.javaClass.simpleName})")
        null
    }

internal fun nativeMeter(
    line: List<Point>,
    battery: Battery,
    needs: ChargerNeeds,
    ground: ChargeGround,
): TripMeter? = orNull { NativeMeter(TripCharge(line, battery, needs, ground.answer, ground.heights, ground.roads)) }

/** The body to ask the route service with for the way from [from] to a charger, keeping off what the driver keeps off. */
internal fun chargerWayRequest(
    from: Point,
    to: Point,
    choices: WayBackChoices,
): String? = orNull { roadLegRequest(from, to, choices.options, choices.off.points, choices.off.streets, emptyList()) }

/** The list without the chargers the car cannot use. */
internal fun NearbyCore.fittingCar(
    car: () -> ElectricCar,
    fits: (Charger, ChargerNeeds) -> Boolean = ::chargerFits,
): NearbyCore =
    NearbyCore(
        query = query,
        read = { answer, ask ->
            val places = read(answer, ask)
            val chosen = car()
            if (ask.target == NearbyTarget.Charging && chosen.on) {
                places?.filter { place -> place.charger?.let { fits(it, chosen.needs()) } ?: true }
            } else {
                places
            }
        },
        covers = covers,
        open = open,
    )
