package app.drawnway.region

import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceFinderTest {
    @Test
    fun accentsAndCapitalsDoNotMatter() {
        assertEquals(listOf("praca", "da", "se"), wordsOf("Praça da SÉ"))
        assertEquals(listOf("天", "安", "门"), wordsOf("天安门"))
    }

    @Test
    fun aNumberAfterAStreetIsTriedAsAHouse() {
        val queries = queriesOf("Avenida Paulista, 1578")
        assertEquals("name:avenida* name:paulista* name:1578*", queries.first().match(anywhere = false))
        assertNull(queries.first().number)
        assertEquals("avenida* paulista*", queries.last().match(anywhere = true))
        assertEquals("1578", queries.last().number)
    }

    @Test
    fun aNumberInFrontIsPartOfTheNameFirstAndThenAHouse() {
        assertEquals(listOf(null, "10"), queriesOf("10 Downing Street").map { it.number })
        assertEquals(listOf("25", "de", "marco"), queriesOf("25 de Março").first().words)
        assertNull(queriesOf("2300").single().number)
    }

    @Test
    fun theBestOfEveryFileComesFirst() {
        fun ranked(
            name: String,
            hasHouse: Boolean,
            score: Double,
        ) = Ranked(FoundPlace(name, "", Point(0.0, 0.0), null), hasHouse, score)
        val weak = List(12) { ranked("weak $it", false, 9.0 + it) }
        val shown = bestOf(weak + ranked("city", false, 1.0) + ranked("house", true, 5.0))
        assertEquals(listOf("house", "city", "weak 0"), shown.take(3).map { it.name })
        assertEquals(12, shown.size)
    }

    @Test
    fun theVeryHouseGoesBeforeANeighborAboutAsFarAndNotBeforeOneMuchNearer() {
        fun house(
            name: String,
            approximate: Boolean,
            score: Double,
        ) = Ranked(FoundPlace(name, "", Point(0.0, 0.0), null, approximate = approximate), hasHouse = true, score)
        val shown = bestOf(listOf(house("neighbor", true, 1.0), house("very one", false, 1.4), house("other city", false, 6.0)))
        assertEquals(listOf("very one", "neighbor", "other city"), shown.map { it.name })
    }

    @Test
    fun theNumberTypedStaysOnTheStreetEvenWhenTheMapHasNotThatHouse() {
        val query = queriesOf("Avenida Paulista, 1234").last()

        fun answer(
            name: String,
            house: String?,
            isStreet: Boolean = true,
        ) = query.answeredBy(FoundPlace(name, "", Point(0.0, 0.0), null), house, isStreet, 1.0).let {
            Triple(it.place.name, it.place.approximate, it.hasHouse)
        }
        assertEquals(Triple("Avenida Paulista, 1234", false, true), answer("Avenida Paulista", "1234"))
        assertEquals(Triple("Avenida Paulista, 1234", true, true), answer("Avenida Paulista", "1230"))
        assertEquals(Triple("Avenida Paulista, 1234", true, false), answer("Avenida Paulista", "20"))
        assertEquals(Triple("Avenida Paulista, 1234", true, false), answer("Avenida Paulista", null))
        val withCity = queriesOf("rua augusta são paulo 100").last()
        val street = FoundPlace("Rua Augusta", "São Paulo", Point(0.0, 0.0), null)
        assertEquals("Rua Augusta, 100", withCity.answeredBy(street, null, true, 1.0).place.name)
        // A shop has no number of a street, not even with the name of one.
        assertEquals(Triple("Avenida Paulista", false, false), answer("Avenida Paulista", null, isStreet = false))
        assertEquals(Triple("Padaria Nova Avenida Paulista", false, false), answer("Padaria Nova Avenida Paulista", null, isStreet = false))
    }

    @Test
    fun nothingTypedAsksNothing() {
        assertTrue(queriesOf(" , ").isEmpty())
        assertTrue(queriesOf("a").isEmpty())
    }

    @Test
    fun whatIsTypedNeverReachesTheSearchAsAnOrder() {
        // Quotes, stars and words the search file gives a meaning to are only letters here.
        assertEquals("name:rua* name:or* name:near*", queriesOf("rua\" OR * NEAR(").single().match(anywhere = false))
    }

    @Test
    fun aNameWrittenTwoWaysIsFoundInEither() {
        assertEquals("name:sao* name:lui*", queriesOf("São Luís").single().match(anywhere = false))
        assertEquals("name:sao* name:lui*", queriesOf("sao luiz").single().match(anywhere = false))
        assertEquals("name:pere*", queriesOf("Peres").single().match(anywhere = false))
    }

    @Test
    fun aHouseOfAnotherStreetOfTheSameNameIsNotTheOneMeant() {
        fun found(
            name: String,
            area: String,
            awayM: Double,
        ) = FoundPlace(name, area, Point(0.0, awayM), awayM)
        val picked = found("Long Street", "Old Quarter, North, Country", 0.0)
        val streets = listOf(found("Long Street", "South", 900.0), found("Long Street", "North", 100.0))
        val south = found("Long Street, 12", "South", 950.0)
        val north = found("Long Street, 12", "North", 990.0)
        assertNull(houseOn(picked, streets, "12", listOf(south)))
        assertEquals(north.point, houseOn(picked, streets, "12", listOf(south, north)))
        assertNull(houseOn(picked, streets, "12", listOf(north.copy(approximate = true))))
        assertNull(houseOn(picked, emptyList(), "12", listOf(north)))
        // The region kept has only the street of the next town.
        assertNull(houseOn(picked, streets.take(1), "12", listOf(south)))
        assertEquals(south.point, houseOn(picked.copy(detail = ""), streets.take(1), "12", listOf(south)))
        assertNull(houseOn(picked, listOf(found("Long Street", "North", 6_000.0)), "12", listOf(north)))
    }
}
