package app.drawnway

import app.drawnway.core.OwnToll
import app.drawnway.core.Point
import app.drawnway.core.TollSum
import java.util.Currency
import java.util.Locale
import kotlin.math.abs

/** The oldest price goes when one more than this is kept. */
private const val MAX_KEPT = 300

/** About 200 meters: a price typed at the same plaza again takes the place of the one before. */
private const val SAME_PLAZA_DEGREES = 0.002
private const val FIELDS = 5
private const val MICROS = 1_000_000.0

/** With what the driver [paid] at a toll, or without a price of theirs there for null. */
internal fun List<OwnToll>.pricedAt(
    at: Point,
    paid: TollSum?,
    month: String,
): List<OwnToll> {
    val others = filterNot { abs(it.at.lat - at.lat) < SAME_PLAZA_DEGREES && abs(it.at.lng - at.lng) < SAME_PLAZA_DEGREES }
    return if (paid == null) others else (others + OwnToll(at, paid, month)).takeLast(MAX_KEPT)
}

internal fun List<OwnToll>.asText(): String =
    joinToString(";") { "${it.at.lat},${it.at.lng},${it.price.amount},${it.price.currency},${it.asOf}" }

/** The prices in a text of [asText]. One that cannot be read is left out. */
internal fun ownTollsOf(text: String): List<OwnToll> =
    text
        .split(';')
        .mapNotNull { one ->
            val fields = one.split(',').takeIf { it.size == FIELDS } ?: return@mapNotNull null
            val numbers = fields.take(FIELDS - 2).mapNotNull { it.toDoubleOrNull()?.takeIf(Double::isFinite) }
            val (lat, lng, amount) = numbers.takeIf { it.size == FIELDS - 2 } ?: return@mapNotNull null
            OwnToll(Point(lat, lng), TollSum(amount, fields[FIELDS - 2]), fields.last())
        }.takeLast(MAX_KEPT)

/** The three letters of the money of [country], or null for a place that has none of its own. */
internal fun currencyOf(country: String): String? =
    try {
        Currency.getInstance(Locale.Builder().setRegion(country).build())?.currencyCode
    } catch (_: IllegalArgumentException) {
        null
    }

/** What a kilometer costs the driver, when they said it and the money of their country is known. */
internal val Preferences.aKilometer: TollSum?
    get() = tripCostPerKmMicros?.let { micros -> currencyOf(country)?.let { TollSum(micros / MICROS, it) } }
