package app.drawnway

import androidx.annotation.StringRes
import java.util.Locale

private const val HUNDRED = 100.0
private const val KM_A_MILE = 1.609344
private const val LITERS_A_UK_GALLON = 4.54609
private const val MICROS = 1_000_000.0

/** Where a car is told by how far a liter takes it. */
private val FAR_ON_A_LITER = setOf("BR", "CL", "CO", "CR", "IN", "JP", "MX")

/** The ways the use of fuel or energy is told around the world, and what its price is for. */
internal enum class FuelUse(
    @StringRes val label: Int,
    @StringRes val price: Int,
) {
    LitersPer100Km(R.string.fuel_liters, R.string.fuel_price_liter),
    KmPerLiter(R.string.fuel_km, R.string.fuel_price_liter),
    MpgUs(R.string.fuel_mpg_us, R.string.fuel_price_gallon),
    MpgUk(R.string.fuel_mpg_uk, R.string.fuel_price_liter),
    KwhPer100Km(R.string.fuel_kwh, R.string.fuel_price_kwh),
    ;

    /** What a kilometer costs, in millionths. Null for numbers that make no price. */
    fun costPerKm(
        use: Double,
        price: Double,
    ): Long? {
        if (use <= 0 || price <= 0) return null
        val cost =
            when (this) {
                LitersPer100Km, KwhPer100Km -> use * price / HUNDRED
                KmPerLiter -> price / use
                MpgUs -> price / (use * KM_A_MILE)
                MpgUk -> price * LITERS_A_UK_GALLON / (use * KM_A_MILE)
            }
        return (cost * MICROS).toLong().takeIf { it in COST_PER_KM_MICROS }
    }
}

/** The way the driver most likely knows the use of their vehicle. */
internal fun Preferences.usualFuelUse(): FuelUse =
    when {
        electricCar.on -> FuelUse.KwhPer100Km
        country.uppercase(Locale.ROOT) == "US" -> FuelUse.MpgUs
        country.uppercase(Locale.ROOT) == "GB" -> FuelUse.MpgUk
        country.uppercase(Locale.ROOT) in FAR_ON_A_LITER -> FuelUse.KmPerLiter
        else -> FuelUse.LitersPer100Km
    }
