package app.drawnway

import androidx.annotation.StringRes
import app.drawnway.core.VehicleSize
import java.math.RoundingMode
import java.text.DecimalFormat

private const val MIN_HEIGHT_M = 1.5
private const val MAX_HEIGHT_M = 5.0
private const val MIN_WIDTH_M = 1.5
private const val MAX_WIDTH_M = 3.0
private const val MIN_LENGTH_M = 3.0
private const val MAX_LENGTH_M = 25.0
private const val MIN_WEIGHT_T = 1.0
private const val MAX_WEIGHT_T = 60.0

private const val FEET_PER_METRE = 3.280839895
private const val POUNDS_PER_TONNE = 2204.62262

private const val KEY_LARGE_VEHICLE = "large_vehicle"

/**
 * One of the four sizes of a large vehicle. Kept in metres and metric tons, shown and typed in
 * feet and pounds by a driver who has distances in miles. The ranges are those the core takes.
 */
enum class VehicleMeasure(
    val key: String,
    @StringRes val label: Int,
    val range: ClosedFloatingPointRange<Double>,
    private val weight: Boolean = false,
) {
    Height("large_vehicle_height_m", R.string.large_vehicle_height, MIN_HEIGHT_M..MAX_HEIGHT_M),
    Width("large_vehicle_width_m", R.string.large_vehicle_width, MIN_WIDTH_M..MAX_WIDTH_M),
    Length("large_vehicle_length_m", R.string.large_vehicle_length, MIN_LENGTH_M..MAX_LENGTH_M),
    Weight("large_vehicle_weight_t", R.string.large_vehicle_weight, MIN_WEIGHT_T..MAX_WEIGHT_T, weight = true),
    ;

    fun unit(units: UnitSystem): String =
        when (units) {
            UnitSystem.Metric -> if (weight) "t" else "m"
            UnitSystem.Imperial -> if (weight) "lb" else "ft"
        }

    private fun perMetric(units: UnitSystem): Double =
        when (units) {
            UnitSystem.Metric -> 1.0
            UnitSystem.Imperial -> if (weight) POUNDS_PER_TONNE else FEET_PER_METRE
        }

    /** What was typed, with a point or a comma. Null when it is not a number inside [range]. */
    fun read(
        typed: String,
        units: UnitSystem,
    ): Double? {
        val number = typed.trim().replace(',', '.').toDoubleOrNull() ?: return null
        return (number / perMetric(units)).takeIf { it in range }
    }

    /** A kept value as text in the driver's units. */
    fun shown(
        metric: Double,
        units: UnitSystem,
        rounding: RoundingMode = RoundingMode.HALF_EVEN,
    ): String = DecimalFormat("0.##").apply { roundingMode = rounding }.format(metric * perMetric(units))
}

/** A van, motorhome or truck, as the driver described it. Calculated routes use it only when [on]. */
data class LargeVehicle(
    val on: Boolean = false,
    val measures: Map<VehicleMeasure, Double> = emptyMap(),
) {
    /** What the core is told. Null when off, or with one of the four not given. */
    val size: VehicleSize?
        get() {
            if (!on || !measures.keys.containsAll(VehicleMeasure.entries)) return null
            return VehicleSize(
                heightM = measures.getValue(VehicleMeasure.Height),
                widthM = measures.getValue(VehicleMeasure.Width),
                lengthM = measures.getValue(VehicleMeasure.Length),
                weightT = measures.getValue(VehicleMeasure.Weight),
            )
        }

    /** With [measure] set to [value], or taken out for null. */
    fun with(
        measure: VehicleMeasure,
        value: Double?,
    ): LargeVehicle = copy(measures = if (value == null) measures - measure else measures + (measure to value))

    fun toValues(): Map<String, String> =
        buildMap {
            put(KEY_LARGE_VEHICLE, on.toString())
            for ((measure, value) in measures) put(measure.key, value.toString())
        }

    companion object {
        val KEYS: List<String> = listOf(KEY_LARGE_VEHICLE) + VehicleMeasure.entries.map { it.key }

        /** As stored. What the values do not say, or say out of range, is left as [kept] has it. */
        fun of(
            values: Map<String, String>,
            kept: LargeVehicle,
        ): LargeVehicle {
            val measures =
                VehicleMeasure.entries.mapNotNull { measure ->
                    val stored = values[measure.key]?.toDoubleOrNull()?.takeIf { it in measure.range }
                    (stored ?: kept.measures[measure])?.let { measure to it }
                }
            return LargeVehicle(values[KEY_LARGE_VEHICLE]?.toBooleanStrictOrNull() ?: kept.on, measures.toMap())
        }
    }
}
