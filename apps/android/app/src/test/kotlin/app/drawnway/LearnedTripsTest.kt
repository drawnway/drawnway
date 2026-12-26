package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class LearnedTripsTest {
    /** A Monday. */
    private val monday = LocalDateTime.of(2026, 11, 2, 8, 0)
    private val work = TripTarget.Route("a1", reversed = false)

    /** The trip to work on the first [days] days of work from that Monday, a little later each day. */
    private fun commute(days: Int): List<TripStart> =
        generateSequence(monday) { it.plusDays(1) }
            .filter { it.dayOfWeek.value <= 5 }
            .take(days)
            .mapIndexed { index, day -> startedAt(work, day.plusMinutes(index * 5L)) }
            .toList()

    private val nextMonday = monday.plusDays(7)

    @Test
    fun aCommuteIsOfferedAfterFiveDaysAndNotBefore() {
        assertNull(commute(4).usualAt(nextMonday))
        assertEquals(work, commute(5).usualAt(nextMonday))
    }

    @Test
    fun fiveTripsInOneDayAreNoHabit() {
        assertNull(List(5) { startedAt(work, monday.plusMinutes(it.toLong())) }.usualAt(nextMonday))
    }

    @Test
    fun itIsOfferedOnlyAboutItsTimeAndOnItsKindOfDay() {
        assertNull(commute(5).usualAt(nextMonday.withHour(17)))
        assertNull(commute(5).usualAt(nextMonday.minusDays(1)))
    }

    @Test
    fun aTripMadeTodayIsNotOfferedAgain() {
        assertNull((commute(5) + startedAt(work, nextMonday)).usualAt(nextMonday.plusMinutes(10)))
    }

    @Test
    fun aHabitGivenUpIsForgotten() {
        assertNull(commute(5).usualAt(monday.plusWeeks(10)))
    }

    @Test
    fun aHabitAroundMidnightIsOne() {
        val late = commute(5).mapIndexed { index, start -> start.copy(minute = if (index % 2 == 0) 23 * 60 + 50 else 10) }

        assertEquals(work, late.usualAt(nextMonday.withHour(23).withMinute(55)))
    }

    @Test
    fun theSamePlaceReachedByRoutesThatEndNearEachOtherIsOneHabit() {
        val starts =
            commute(5).mapIndexed { index, start -> start.copy(target = TripTarget.Place(PlacePin(Point(index * 0.0002, 0.0), "Work"))) }

        assertEquals(PlacePin(Point(0.0, 0.0), "Work"), (starts.usualAt(nextMonday) as TripTarget.Place).pin)
    }

    @Test
    fun aPlaceIsFrequentFromTheFifthTripAndTheMostVisitedComesFirst() {
        fun trips(
            count: Int,
            lat: Double,
            name: String?,
        ) = List(count) { startedAt(TripTarget.Place(PlacePin(Point(lat, 0.0), name)), monday) }
        val library = PlacePin(Point(3.0, 0.0), "Library", "id")
        val starts =
            trips(5, 1.0, "Museum") + trips(4, 2.0, "Market") + trips(9, 3.0, "Library") + trips(1, 4.0, null) + trips(5, 4.0005, "Gym")

        val found = starts.frequentPlaces(listOf(library))

        // The one with no name on one of its trips takes the name of the others. The saved one has its own button.
        assertEquals(listOf("Gym" to 6, "Museum" to 5), found.map { it.place.name to it.trips })
        assertEquals(listOf("Museum"), starts.withoutPlace(found.first().place).frequentPlaces(listOf(library)).map { it.place.name })
        assertEquals(
            emptyList<FrequentPlace>(),
            List(5) { startedAt(TripTarget.Route("b2", reversed = false), monday) }.frequentPlaces(emptyList()),
        )
    }

    @Test
    fun aFrequentPlaceForgottenLeavesNoneOfItsTrips() {
        fun at(
            lng: Double,
            name: String? = null,
        ) = startedAt(TripTarget.Place(PlacePin(Point(0.0, lng), name)), monday)
        // The one with a name is at an edge of the group, too far from the trips on the other.
        val starts = listOf(at(0.0), at(0.001, "Museum")) + List(5) { at(-0.001) }
        val found = starts.frequentPlaces(emptyList()).single()

        assertEquals("Museum" to 7, found.place.name to found.trips)
        assertEquals(emptyList<TripStart>(), starts.withoutPlace(found.place))

        // Trips between two places are counted for the first, and stay with it when the other is forgotten.
        val between = listOf(at(1.0)) + List(5) { at(1.002) } + List(5) { at(1.001) }
        val (one, other) = between.frequentPlaces(emptyList())
        assertEquals(listOf(one), between.withoutPlace(other.place).frequentPlaces(emptyList()))
    }

    @Test
    fun theStartsComeBackAsTheyWereKeptAndADamagedLineIsLeftOut() {
        val starts =
            listOf(
                startedAt(work, monday),
                startedAt(TripTarget.Route("b2", reversed = true), monday),
                startedAt(TripTarget.Place(PlacePin(Point(1.5, -2.5), "Museum")), monday),
                startedAt(TripTarget.Place(PlacePin(Point(1.5, -2.5))), monday),
            )

        val damaged = listOf("", "nonsense", "1|9999|a1||", "1|10||95.0,0|").joinToString("\n").replace('|', '\t')

        assertEquals(starts, decodeStarts(encodeStarts(starts) + damaged))
        assertEquals(emptyList<TripStart>(), decodeStarts(null))
    }
}
