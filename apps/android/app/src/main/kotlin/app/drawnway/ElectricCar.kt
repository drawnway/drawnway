package app.drawnway

import androidx.annotation.StringRes
import app.drawnway.core.Battery
import app.drawnway.core.ChargerNeeds
import app.drawnway.core.Plug

private const val MAX_KWH = 300.0
private const val MAX_KWH_PER_100_KM = 200.0
private const val MAX_KW = 500.0
private const val KEY_ELECTRIC = "electric_car"
private const val KEY_RESERVE = "electric_reserve"
private const val KEY_OUTSIDE = "electric_outside_c"
private const val KEY_PLUGS = "electric_plugs"
private const val KEY_LEAST_KW = "electric_least_kw"
private const val KEY_LEARNED = "electric_learned"
private const val DEFAULT_RESERVE = 10
private const val MILD_C = 20

/** How many trips are kept to learn from. The core reads the last of them. */
private const val TRIPS_KEPT = 10

internal val RESERVE_PERCENTS = 5..50
internal val OUTSIDE_C = -30..45

/** The least power that can be asked of a charger, in kilowatts. */
internal val LEAST_KW = 1.0..MAX_KW

/** The three numbers the range is told from, as every maker gives them. */
enum class BatteryMeasure(
    val key: String,
    @StringRes val label: Int,
    val range: ClosedFloatingPointRange<Double>,
) {
    Capacity("electric_kwh", R.string.electric_capacity, 1.0..MAX_KWH),
    Consumption("electric_kwh_per_100_km", R.string.electric_consumption, 1.0..MAX_KWH_PER_100_KM),
    Power("electric_max_kw", R.string.electric_power, 1.0..MAX_KW),
}

/** An electric vehicle, as the driver described it. */
data class ElectricCar(
    val on: Boolean = false,
    val measures: Map<BatteryMeasure, Double> = emptyMap(),
    /** The charge to arrive with, in percent. */
    val reservePercent: Int = DEFAULT_RESERVE,
    /** How cold or hot it is outside, as the driver says it. */
    val outsideC: Int = MILD_C,
    /** The plugs the car takes. None chosen offers every charger. */
    val plugs: Set<Plug> = emptySet(),
    /** The least power a charger must give. Null takes any. */
    val leastKw: Double? = null,
    /** Real use over estimated use on past trips, oldest first. */
    val learned: List<Double> = emptyList(),
) {
    /** The battery with [percent] in it. Null when off, or with one of the three not given. */
    fun battery(percent: Int): Battery? {
        if (!on || !measures.keys.containsAll(BatteryMeasure.entries)) return null
        return Battery(
            kwh = measures.getValue(BatteryMeasure.Capacity),
            kwhPer100Km = measures.getValue(BatteryMeasure.Consumption),
            maxKw = measures.getValue(BatteryMeasure.Power),
            nowPercent = percent.toDouble(),
            reservePercent = reservePercent.toDouble(),
            temperatureC = outsideC.toDouble(),
            learned = learned,
        )
    }

    /** What a charger must have for this car. */
    fun needs(): ChargerNeeds = ChargerNeeds(plugs.sorted(), leastKw)

    /** With the [ratio] of one more trip. */
    fun learn(ratio: Double): ElectricCar = copy(learned = (learned + ratio).takeLast(TRIPS_KEPT))

    /** With [measure] set to [value], or taken out for null. */
    fun with(
        measure: BatteryMeasure,
        value: Double?,
    ): ElectricCar = copy(measures = if (value == null) measures - measure else measures + (measure to value))

    fun toValues(): Map<String, String> =
        buildMap {
            put(KEY_ELECTRIC, on.toString())
            for ((measure, value) in measures) put(measure.key, value.toString())
            put(KEY_RESERVE, reservePercent.toString())
            put(KEY_OUTSIDE, outsideC.toString())
            put(KEY_PLUGS, plugs.sorted().joinToString(",") { it.name })
            leastKw?.let { put(KEY_LEAST_KW, it.toString()) }
            if (learned.isNotEmpty()) put(KEY_LEARNED, learned.joinToString(","))
        }

    companion object {
        val KEYS: List<String> =
            listOf(KEY_ELECTRIC, KEY_RESERVE, KEY_OUTSIDE, KEY_PLUGS, KEY_LEAST_KW, KEY_LEARNED) + BatteryMeasure.entries.map { it.key }

        /** As stored. What the values do not say, or say out of range, is left as [kept] has it. */
        fun of(
            values: Map<String, String>,
            kept: ElectricCar,
        ): ElectricCar {
            val measures =
                BatteryMeasure.entries.mapNotNull { measure ->
                    val stored = values[measure.key]?.toDoubleOrNull()?.takeIf { it in measure.range }
                    (stored ?: kept.measures[measure])?.let { measure to it }
                }
            val plugs = values[KEY_PLUGS]?.split(',')?.mapNotNull { name -> Plug.entries.firstOrNull { it.name == name } }
            return ElectricCar(
                on = values[KEY_ELECTRIC]?.toBooleanStrictOrNull() ?: kept.on,
                measures = measures.toMap(),
                reservePercent = values[KEY_RESERVE]?.toIntOrNull()?.takeIf { it in RESERVE_PERCENTS } ?: kept.reservePercent,
                outsideC = values[KEY_OUTSIDE]?.toIntOrNull()?.takeIf { it in OUTSIDE_C } ?: kept.outsideC,
                plugs = plugs?.toSet() ?: kept.plugs,
                leastKw = values[KEY_LEAST_KW]?.toDoubleOrNull()?.takeIf { it in LEAST_KW } ?: kept.leastKw,
                learned =
                    values[KEY_LEARNED]?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeLast(TRIPS_KEPT)
                        ?: kept.learned,
            )
        }
    }
}
