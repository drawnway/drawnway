package app.drawnway

import app.drawnway.core.Battery
import app.drawnway.core.ChargerNeeds
import app.drawnway.core.DriveState
import app.drawnway.core.LiveCharge
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import app.drawnway.core.isAtCharger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What the screen shows of the battery during and after a drive. */
data class ChargeView(
    /** Null with no electric car, no route, or before the first position. */
    val live: LiveCharge? = null,
    /** The charger the driver is going to. */
    val target: NearbyPlace? = null,
    val atCharger: Boolean = false,
    val asking: Boolean = false,
    /** The chargers could not be asked for. */
    val failed: Boolean = false,
    /** No charger can be got to with what is left. */
    val none: Boolean = false,
    /** The charger was given up with no other in reach: nobody is sent on. */
    val holding: Boolean = false,
    /** After arrival: the estimate, for the driver to say what the car shows. */
    val arrivedPercent: Int? = null,
)

/** What the screen can do about the battery during and after a drive. */
class ElectricActions(
    val view: StateFlow<ChargeView> = MutableStateFlow(ChargeView()),
    /** The car shows this much more, or less, than the estimate. */
    val nudge: (Int) -> Unit = {},
    /** The car shows this much. */
    val set: (Int) -> Unit = {},
    val go: () -> Unit = {},
    /** The charger is taken or broken. */
    val taken: () -> Unit = {},
    /** Back to the route. */
    val back: () -> Unit = {},
    /** What was left at the end, to learn the use of the car. Null when not said. */
    val learnt: (Int?) -> Unit = {},
)

/** What the drive of an electric car needs done outside. */
internal class ElectricOutside(
    /** Tells the driver that the battery will not take them to the end. */
    val say: () -> Unit,
    /** Whether the driver is going to a charger, for the core not to speak of leaving the line. */
    val setStop: (Boolean) -> Unit,
    /** Asks for a way from here, when the driver is off the route, in place of any asked for before. */
    val askWay: () -> Unit,
    /** Marks a charger on the map, or takes the mark off. */
    val show: (LoadedRoute?, NearbyPlace?) -> Unit,
    val keep: ((ElectricCar) -> ElectricCar) -> Unit,
    /** Keeps the charge, for a trip taken up after the app was closed. */
    val keepPercent: (Int) -> Unit = {},
    /** Nobody waits for the way asked for any more. */
    val dropWay: () -> Unit = {},
)

/** What a meter was made for. Another route or another car needs another. */
private data class MeterFor(
    val load: ULong,
    val car: ElectricCar,
)

private fun TripMeter.moved(
    route: LoadedRoute,
    now: DriveState,
): LiveCharge? = moved(now.position, route.lengthMeters - now.remainingM, now.offRoute)

/**
 * The battery while a route is driven, and the way to a charger. The line of the route is never
 * changed: the way to a charger is a path of its own, and the way back leads to the line again.
 * Used from the main thread.
 */
internal class ElectricDrive(
    private val state: StateFlow<UiState>,
    private val drive: StateFlow<DriveState?>,
    private val charge: ChargeActions,
    private val outside: ElectricOutside,
    private val scope: CoroutineScope,
    private val dispatchers: DriveDispatchers,
    private val meterOf: (List<Point>, Battery, ChargerNeeds, ChargeGround) -> TripMeter? = ::nativeMeter,
) {
    private val shown = MutableStateFlow(ChargeView())
    val view: StateFlow<ChargeView> = shown.asStateFlow()

    private var meter: TripMeter? = null
    private var built: MeterFor? = null
    private var building: Job? = null
    private var asking: Job? = null
    private var telling: Job? = null
    private var grounding: Job? = null

    /** Taken or broken on this trip, for a meter made anew. */
    private val givenUp = mutableListOf<Point>()

    /** How often the charge was told: an answer from before the last one is of an older charge. */
    private var tellings = 0

    /** A demonstration drives no battery down: the last one known stays. */
    private var counts = false

    val actions =
        ElectricActions(
            view = view,
            nudge = { by -> shown.value.live?.let { set(it.nowPercent.roundToInt() + by) } },
            set = ::set,
            go = ::go,
            taken = ::taken,
            back = ::back,
            learnt = ::learnt,
        )

    /** Whether the driver is headed somewhere else than the route. */
    val detouring: Boolean
        get() = shown.value.target != null || shown.value.holding

    fun follow() {
        scope.launch(dispatchers.main) { drive.collect { now -> now?.let { step(it) } } }
        // The driver may have left while the chargers of the route were on their way.
        scope.launch(dispatchers.main) {
            charge.answers.collect {
                // Only the last is called off with its meter.
                telling?.cancel()
                telling = scope.launch(dispatchers.main) { tellMeter() }
            }
        }
        // Hills counted on the way.
        scope.launch(dispatchers.main) {
            charge.heights.last.drop(1).collect { heights ->
                val line = state.value.route?.line
                if (line != null && heights?.of(line) != null) {
                    grounding?.cancel()
                    grounding =
                        scope.launch(dispatchers.main) {
                            // One being made may have been begun before the hills were known.
                            building?.join()
                            val ground = charge.ground(line)
                            tell { it.ground(ground.heights, ground.roads) }
                        }
                }
            }
        }
        scope.launch(dispatchers.main) { charge.percent.drop(1).collect { outside.keepPercent(it) } }
        scope.launch(dispatchers.main) { state.map { it.phase }.distinctUntilChanged().collect { phase(it) } }
    }

    private fun phase(phase: Phase) {
        val live = shown.value.live
        when {
            phase == Phase.Arrived && live != null && counts -> shown.update { it.copy(arrivedPercent = live.nowPercent.roundToInt()) }
            else -> reset()
        }
    }

    /** What asks the meter goes before it is closed. */
    private fun dropMeter() {
        building?.cancel()
        asking?.cancel()
        telling?.cancel()
        grounding?.cancel()
        meter?.close()
        meter = null
    }

    private fun reset() {
        dropMeter()
        givenUp.clear()
        built = null
        if (detouring) outside.setStop(false)
        if (shown.value.target != null) outside.show(state.value.route, null)
        shown.value = ChargeView()
    }

    private fun step(now: DriveState) {
        val ui = state.value
        if (ui.phase != Phase.Driving || ui.paused) return
        val route = ui.route?.takeIf { it.toPlace == null && !ui.freeDrive } ?: return
        val car = ui.preferences.electricCar
        val wanted = MeterFor(route.load, car.copy(learned = emptyList()))
        if (wanted != built) {
            build(route, car, wanted)
        } else if (now.confident) {
            val at = shown.value.target?.position
            meter?.moved(route, now)?.let(::publish)
            shown.update { it.copy(atCharger = at != null && isAtCharger(now.position, at)) }
        }
    }

    private fun build(
        route: LoadedRoute,
        car: ElectricCar,
        wanted: MeterFor,
    ) {
        // The charge counted so far goes on into the new meter.
        val soFar = shown.value.live?.nowPercent
        built = wanted
        // Who waits for the way to a charger still does.
        val goesOn = shown.value.asking
        dropMeter()
        counts = !state.value.demo
        shown.update { it.copy(asking = false) }
        val battery = car.battery(charge.percent.value)
        if (battery == null) {
            // On the way to a charger the path held leads there: the way back to the line takes its place.
            if (detouring) back()
            shown.value = ChargeView()
            return
        }
        building =
            scope.launch(dispatchers.main) {
                val from = soFar?.let { battery.copy(nowPercent = it) } ?: battery
                val ground = charge.ground(route.line)
                meter = withContext(dispatchers.compute) { meterOf(route.line, from, car.needs(), ground) }
                // Where the driver is, before anything is told: a charger already passed is not ahead.
                drive.value
                    ?.takeIf { it.confident }
                    ?.let { meter?.moved(route, it) }
                    ?.let(::publish)
                leaveOutGivenUp()
                if (ground.answer == null) tellMeter()
                if (goesOn && shown.value.target == null) go()
            }
    }

    /** The chargers known of the route, for a meter made before they were. */
    private suspend fun tellMeter() {
        val ui = state.value
        val answer = ui.route?.let { charge.answers.value?.of(it.line) } ?: return
        val needs = ui.preferences.electricCar.needs()
        tell { it.chargers(answer, needs) }
    }

    /** Tells the meter of this trip something more, and shows what comes of it. */
    private suspend fun tell(more: (TripMeter) -> LiveCharge?) {
        val asked = meter ?: return
        val live = live(asked, more)
        if (live != null && asked === meter && state.value.phase == Phase.Driving) publish(live)
    }

    /** The charge with something more known. Asked again when it was told of meanwhile, as set right by the driver. */
    private suspend fun live(
        asked: TripMeter,
        tell: (TripMeter) -> LiveCharge?,
    ): LiveCharge? {
        var warn = false
        while (true) {
            val before = tellings
            val found = withContext(dispatchers.compute) { tell(asked) } ?: return null
            // The meter warns once.
            warn = warn || found.warn
            if (before == tellings || asked !== meter) return found.copy(warn = warn)
        }
    }

    private fun leaveOutGivenUp() {
        val told = givenUp.mapNotNull { meter?.giveUp(it) }
        told.lastOrNull()?.let { last -> publish(last.copy(warn = told.any { it.warn })) }
    }

    private fun publish(live: LiveCharge) {
        tellings++
        shown.update { it.copy(live = live) }
        if (counts) charge.percent.value = live.nowPercent.roundToInt()
        if (live.warn) outside.say()
    }

    private fun set(percent: Int) {
        meter?.correct(percent.toDouble())?.let(::publish)
    }

    private fun go() {
        val route = state.value.route ?: return
        val next = shown.value.live?.next
        if (next != null) head(route, next.place) else askThenGo(route)
    }

    private fun askThenGo(route: LoadedRoute) {
        if (shown.value.asking) return
        shown.update { it.copy(asking = true, failed = false, none = false) }
        asking =
            scope.launch(dispatchers.main) {
                val needs =
                    state.value.preferences.electricCar
                        .needs()
                val answer = charge.answers.value?.of(route.line) ?: charge.chargers(route.line)
                val asked = meter
                val live = if (answer == null || asked == null) null else live(asked) { it.chargers(answer, needs) }
                shown.update { it.copy(asking = false, failed = live == null) }
                // The drive ended, or another route came, while the answer was on its way.
                if (live == null || asked !== meter) return@launch
                publish(live)
                val place = live.next?.place
                if (place == null) shown.update { it.copy(none = true) } else head(route, place)
            }
    }

    private fun head(
        route: LoadedRoute,
        place: NearbyPlace,
    ) {
        shown.update { it.copy(target = place, atCharger = false, none = false, holding = false, failed = false) }
        outside.setStop(true)
        outside.show(route, place)
        outside.askWay()
    }

    private fun taken() {
        val route = state.value.route ?: return
        val target = shown.value.target ?: return
        val live = meter?.giveUp(target.position) ?: return
        givenUp += target.position
        publish(live)
        val next = live.next?.place
        if (next != null) {
            head(route, next)
        } else {
            shown.update { it.copy(target = null, atCharger = false, none = true, holding = true) }
            outside.show(route, null)
            // The way to it is not followed any more, nor waited for.
            outside.dropWay()
            outside.setStop(true)
        }
    }

    private fun back() {
        val route = state.value.route ?: return
        shown.update { it.copy(target = null, atCharger = false, none = false, holding = false) }
        outside.setStop(false)
        outside.show(route, null)
        outside.askWay()
    }

    private fun learnt(left: Int?) {
        if (left != null) {
            meter?.ratio(left.toDouble())?.let { ratio -> outside.keep { it.learn(ratio) } }
            charge.percent.value = left
        }
        shown.update { it.copy(arrivedPercent = null) }
    }

    /** The way back as [core] asks for it, turned to the charger while the driver is going to one. */
    fun around(
        core: WayBackCore,
        choices: () -> WayBackChoices,
    ): WayBackCore = core.goingTo({ detouring }) { instead(it, choices) }

    private fun instead(
        back: WayBackRequest,
        choices: () -> WayBackChoices,
    ): WayBackRequest? {
        val now = shown.value
        val target = now.target
        return when {
            target != null -> {
                drive.value?.position?.let { from -> chargerWayRequest(from, target.position, choices())?.let { WayBackRequest(it) } }
            }

            now.holding -> {
                null
            }

            else -> {
                back
            }
        }
    }
}

/** Marks the charger the driver is going to on the map, or takes the mark off. */
internal fun MutableStateFlow<UiState>.showCharger(
    route: LoadedRoute?,
    place: NearbyPlace?,
) {
    val charger = place?.takeIf { route != null }
    update {
        val nearby =
            when {
                charger != null -> NearbyState(route, target = NearbyTarget.Charging, places = listOf(charger))

                it.charger != null && it.nearby.places == listOf(it.charger) -> NearbyState()

                // The driver looked for something else meanwhile.
                else -> it.nearby
            }
        it.copy(nearby = nearby, charger = charger)
    }
}
