package app.drawnway

import app.drawnway.core.RoadChoice
import app.drawnway.core.TollSum
import java.math.BigDecimal
import java.math.RoundingMode

/** What driving a way costs, without the tolls, whose price is not known before the way is chosen. */
internal data class WayCost(
    val running: BigDecimal,
    val currency: String,
    /** The way has a toll, so it costs more than [running]. */
    val hasToll: Boolean,
)

/** The cost of each of these ways, or nothing when the driver never said what a kilometer costs. */
internal fun List<RoadChoice>.costs(aKilometer: TollSum?): List<WayCost> {
    val each = aKilometer ?: return emptyList()
    return map { way ->
        val sum = BigDecimal.valueOf(way.lengthM / METERS_IN_KM).multiply(BigDecimal.valueOf(each.amount))
        WayCost(sum.setScale(CENTS, RoundingMode.HALF_UP), each.currency, way.hasToll)
    }
}

/**
 * The way that is surely the cheapest, or null. One with a toll never is, for its price is
 * missing. The others with a toll cost at least what is known of them, so they can still lose.
 */
internal fun List<WayCost>.cheapest(): Int? {
    val least = minOfOrNull { it.running } ?: return null
    val cheap = withIndex().filter { it.value.running.compareTo(least) == 0 }
    return cheap.singleOrNull()?.takeIf { size > 1 && !it.value.hasToll }?.index
}

/** [whole] in [people] parts that add up to it to the last cent: the first ones pay the cents left over. */
internal fun sharesOf(
    whole: BigDecimal,
    people: Int,
): List<BigDecimal> {
    require(people > 0) { "nobody to pay" }
    val (part, left) =
        whole
            .setScale(CENTS, RoundingMode.HALF_UP)
            .movePointRight(CENTS)
            .toBigIntegerExact()
            .divideAndRemainder(people.toBigInteger())
    return List(people) { index -> BigDecimal(if (index < left.toInt()) part + 1.toBigInteger() else part, CENTS) }
}

private const val METERS_IN_KM = 1000.0
private const val CENTS = 2
