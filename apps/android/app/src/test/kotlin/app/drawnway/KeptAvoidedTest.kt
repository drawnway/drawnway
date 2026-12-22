package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Public landmarks of Paris and London.
private val LOUVRE = Point(48.8606, 2.3376)
private val CONCORDE = Point(48.8656, 2.3212)
private val ARC = Point(48.8738, 2.2950)
private val EIFFEL = Point(48.8584, 2.2945)
private val LONDON_EYE = Point(51.5033, -0.1196)

class KeptAvoidedTest {
    private val way = listOf(LOUVRE, ARC)

    @Test
    fun thePlansOwnGoFirstThenTheKeptNearestTheStraightLine() {
        assertEquals(listOf(EIFFEL, CONCORDE), spotsToAvoid(listOf(EIFFEL), listOf(LONDON_EYE, CONCORDE), way))
        assertEquals(listOf(CONCORDE, EIFFEL), spotsToAvoid(emptyList(), listOf(EIFFEL, CONCORDE), way))
    }

    @Test
    fun bothTogetherStayWithinTheLimit() {
        val own = List(MAX_AVOIDED - 1) { Point(48.87 + it * 0.001, 2.31) }

        assertEquals(own + CONCORDE, spotsToAvoid(own, listOf(EIFFEL, CONCORDE), way))
    }

    @Test
    fun aKeptSpotAtAnEndOrAlreadyOwnIsNotSent() {
        assertEquals(emptyList<Point>(), spotsToAvoid(emptyList(), listOf(ARC, LOUVRE), way))
        assertEquals(listOf(CONCORDE), spotsToAvoid(listOf(CONCORDE), listOf(CONCORDE), way))
    }

    @Test
    fun whatIsStoredReadsBack() {
        val spots = listOf(KeptSpot(CONCORDE, "Place de la\tConcorde"), KeptSpot(ARC))

        assertEquals(listOf(KeptSpot(CONCORDE, "Place de la Concorde"), KeptSpot(ARC)), decodeAvoided(encodeAvoided(spots)))
    }

    @Test
    fun badAndRepeatedLinesAreLeftOutAndTheRestIsBounded() {
        val bad =
            listOf(
                listOf("x", "2", "name"),
                listOf("91.0", "2.0", ""),
                listOf("NaN", "2.0", ""),
                listOf("48.0"),
                listOf("48.8656", "2.3212", ""),
                listOf("48.8656", "2.3212", "again"),
            ).joinToString("\n") { it.joinToString("\t") }
        val many = List(MAX_KEPT_AVOIDED + 5) { KeptSpot(Point(1.0, it * 0.001)) }

        assertEquals(listOf(KeptSpot(CONCORDE)), decodeAvoided(bad))
        assertEquals(MAX_KEPT_AVOIDED, decodeAvoided(encodeAvoided(many)).size)
    }

    @Test
    fun aSpotIsKeptOnceAndOnlyWhileThereIsRoom() {
        val full = List(MAX_KEPT_AVOIDED) { KeptSpot(Point(1.0, it * 0.001)) }

        assertNull(withKept(full, KeptSpot(ARC)))
        assertNull(withKept(listOf(KeptSpot(ARC)), KeptSpot(ARC, "Arc")))
    }

    @Test
    fun aSpotTakesTheNameOfAPlaceOrRoadAtIt() {
        val beside = listOf(Point(48.86565, 2.3200), Point(48.86565, 2.3225))
        val farther = listOf(Point(48.8658, 2.3200), Point(48.8658, 2.3225))

        assertEquals("Concorde", placeNameAt(listOf(PlacePin(CONCORDE, "Concorde")), CONCORDE))
        assertNull(placeNameAt(listOf(PlacePin(ARC, "Arc")), CONCORDE))
        assertEquals("near", nearestRoadName(listOf("far" to farther, "near" to beside), CONCORDE))
        assertNull(nearestRoadName(listOf("near" to beside), ARC))
    }
}
