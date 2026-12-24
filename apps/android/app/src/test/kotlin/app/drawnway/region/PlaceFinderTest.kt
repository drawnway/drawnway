package app.drawnway.region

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
    fun aNameThatStartsWithANumberIsOnlyAName() {
        assertNull(queriesOf("25 de Março").single().number)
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
}
