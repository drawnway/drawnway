package app.drawnway

/** More than a household keeps, and few enough to pick from a row of chips. */
internal const val MAX_VEHICLES = 8

private const val MAX_VEHICLE_NAME = 30
private const val MAX_LINE = 4_096
private const val KEY_AT = "garage_at"
private const val KEY_NAME = "garage_name"
private const val KEY_PARKED = "garage_vehicle_"
private const val FIELD = '\t'

internal val GARAGE_KEYS = listOf(KEY_AT, KEY_NAME) + List(MAX_VEHICLES - 1) { "$KEY_PARKED$it" }

/**
 * The choices that belong to a vehicle and not to the driver. What was learned of its battery
 * is inside [electricCar], so it stays with the vehicle it was learned on.
 */
data class VehicleSetup(
    val shape: VehicleShape = VehicleShape.Car,
    val color: VehicleColor = VehicleColor.White,
    val decoration: VehicleTheme = VehicleTheme.None,
    val ridden: RiddenVehicle = RiddenVehicle.Car,
    val largeVehicle: LargeVehicle = LargeVehicle(),
    val plate: String? = null,
    val electricCar: ElectricCar = ElectricCar(),
    val aboard: Aboard = Aboard.One,
    val costPerKmMicros: Long? = null,
) {
    fun applyTo(preferences: Preferences): Preferences =
        preferences.copy(
            shape = shape,
            color = color,
            decoration = decoration,
            ridden = ridden,
            largeVehicle = largeVehicle,
            plate = plate,
            electricCar = electricCar,
            aboard = aboard,
            tripCostPerKmMicros = costPerKmMicros,
        )

    companion object {
        fun of(preferences: Preferences): VehicleSetup =
            with(preferences) {
                VehicleSetup(shape, color, decoration, ridden, largeVehicle, plate, electricCar, aboard, tripCostPerKmMicros)
            }
    }
}

/** A vehicle of the garage. An empty [name] is shown by its number. */
data class ParkedVehicle(
    val name: String,
    val setup: VehicleSetup = VehicleSetup(),
) {
    /** The name, then what differs from a vehicle nobody described, in the keys of the preferences. */
    fun line(): String {
        val plain = Preferences().toValues()
        val own = setup.applyTo(Preferences()).toValues().filter { (key, value) -> plain[key] != value }
        return name + FIELD + own.entries.joinToString(FIELD.toString()) { "${it.key}=${it.value}" }
    }

    companion object {
        /** What [line] wrote. It may come from a backup file: null for a text that is not one. */
        fun of(line: String): ParkedVehicle? {
            if (line.length > MAX_LINE || FIELD !in line) return null
            val fields = line.split(FIELD)
            val values =
                fields
                    .drop(1)
                    .map { it.split('=', limit = 2) }
                    .filter { it.size == 2 }
                    .associate { it[0] to it[1] }
            return ParkedVehicle(vehicleName(fields.first()), VehicleSetup.of(preferencesOf(values)))
        }
    }
}

/**
 * The vehicles beside the one in use. The one in use is in [Preferences] itself, so the rest of
 * the app reads it as before: here are only its name and its place in the list.
 */
data class Garage(
    val name: String = "",
    val at: Int = 0,
    val parked: List<ParkedVehicle> = emptyList(),
) {
    val size: Int get() = parked.size + 1

    /** The names in the order they are listed, the one in use at [at]. */
    val names: List<String> get() = parked.map { it.name }.toMutableList().apply { add(at, name) }
}

private fun vehicleName(typed: String): String =
    cleanName(typed)
        ?.take(MAX_VEHICLE_NAME)
        ?.trim()
        .orEmpty()

/** Every vehicle, the one in use with the choices as they are now. */
private fun Preferences.vehicles(): List<ParkedVehicle> =
    garage.parked.toMutableList().apply { add(garage.at, ParkedVehicle(garage.name, VehicleSetup.of(this@vehicles))) }

/** The choices with the vehicle at [index] of [all] in use and the others parked, in one change. */
private fun Preferences.using(
    all: List<ParkedVehicle>,
    index: Int,
): Preferences = all[index].setup.applyTo(this).copy(garage = Garage(all[index].name, index, all.filterIndexed { i, _ -> i != index }))

/** A new vehicle, in use at once so the page shows what is chosen for it. A full garage takes none. */
internal fun Preferences.addVehicle(name: String): Preferences =
    if (garage.size >= MAX_VEHICLES) this else using(vehicles() + ParkedVehicle(vehicleName(name)), garage.size)

internal fun Preferences.switchVehicle(index: Int): Preferences =
    if (index == garage.at || index !in 0 until garage.size) this else using(vehicles(), index)

internal fun Preferences.renameVehicle(
    index: Int,
    name: String,
): Preferences = using(vehicles().mapIndexed { i, kept -> if (i == index) kept.copy(name = vehicleName(name)) else kept }, garage.at)

/** Without the vehicle at [index]. The last one cannot go. */
internal fun Preferences.removeVehicle(index: Int): Preferences {
    if (garage.size < 2 || index !in 0 until garage.size) return this
    val rest = vehicles().filterIndexed { i, _ -> i != index }
    val inUse = if (index < garage.at) garage.at - 1 else garage.at.coerceAtMost(rest.lastIndex)
    return using(rest, inUse)
}

/** Whether another vehicle is in use than in [before]. */
internal fun Preferences.changedVehicle(before: Preferences): Boolean = garage.at != before.garage.at || garage.size != before.garage.size

/** The garage as text, for the store and for a backup. */
internal fun Preferences.garageValues(): Map<String, String> =
    buildMap {
        put(KEY_AT, garage.at.toString())
        put(KEY_NAME, garage.name)
        garage.parked.forEachIndexed { index, vehicle -> put("$KEY_PARKED$index", vehicle.line()) }
    }

/** The garage of the values, or [kept]'s when they come from before there was one. */
internal fun Preferences.withGarage(
    values: Map<String, String>,
    kept: Preferences,
): Preferences {
    val at = values[KEY_AT]?.toIntOrNull() ?: return copy(garage = kept.garage)
    val parked = (0 until MAX_VEHICLES - 1).mapNotNull { index -> values["$KEY_PARKED$index"]?.let(ParkedVehicle::of) }
    return copy(garage = Garage(vehicleName(values[KEY_NAME].orEmpty()), at.coerceIn(0, parked.size), parked))
}
