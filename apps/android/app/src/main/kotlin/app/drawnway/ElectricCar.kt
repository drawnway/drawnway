package app.drawnway

import android.util.Log
import androidx.annotation.StringRes
import app.drawnway.core.Battery
import app.drawnway.core.ChargePlan
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.chargePlan
import app.drawnway.core.chargersQuery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "ElectricCar"
private const val MAX_KWH = 300.0
private const val MAX_KWH_PER_100_KM = 200.0
private const val MAX_KW = 500.0
private const val KEY_ELECTRIC = "electric_car"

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
) {
    /** The battery with [percent] in it. Null when off, or with one of the three not given. */
    fun battery(percent: Int): Battery? {
        if (!on || !measures.keys.containsAll(BatteryMeasure.entries)) return null
        return Battery(
            kwh = measures.getValue(BatteryMeasure.Capacity),
            kwhPer100Km = measures.getValue(BatteryMeasure.Consumption),
            maxKw = measures.getValue(BatteryMeasure.Power),
            nowPercent = percent.toDouble(),
        )
    }

    /** With [measure] set to [value], or taken out for null. */
    fun with(
        measure: BatteryMeasure,
        value: Double?,
    ): ElectricCar = copy(measures = if (value == null) measures - measure else measures + (measure to value))

    fun toValues(): Map<String, String> =
        buildMap {
            put(KEY_ELECTRIC, on.toString())
            for ((measure, value) in measures) put(measure.key, value.toString())
        }

    companion object {
        val KEYS: List<String> = listOf(KEY_ELECTRIC) + BatteryMeasure.entries.map { it.key }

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
            return ElectricCar(values[KEY_ELECTRIC]?.toBooleanStrictOrNull() ?: kept.on, measures.toMap())
        }
    }
}

/** What the range of an electric car on a route is told with. */
class ChargeActions(
    /** Asks the map service for the chargers beside a route, at a tap. Null with no answer. */
    val chargers: suspend (List<Point>) -> ByteArray? = { null },
    /** Where to charge, with the chargers of an answer or with none known. Null when it cannot be told. */
    val plan: suspend (List<Point>, Battery, ByteArray?) -> ChargePlan? = { _, _, _ -> null },
)

internal fun chargeActions(
    ask: suspend (String) -> ByteArray?,
    compute: CoroutineDispatcher,
): ChargeActions {
    val orNull: suspend (() -> Any?) -> Any? = { read ->
        withContext(compute) {
            try {
                read()
            } catch (e: CoreException) {
                Log.w(TAG, "No range can be told (${e.javaClass.simpleName})")
                null
            }
        }
    }
    return ChargeActions(
        chargers = { line -> (orNull { chargersQuery(line) } as String?)?.let { ask(it) } },
        plan = { line, battery, answer -> orNull { chargePlan(line, battery, answer) } as ChargePlan? },
    )
}
