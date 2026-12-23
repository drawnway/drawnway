package app.drawnway

import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class AvoidStreetTest {
    private fun street(name: String) = FoundPlace(name = name, detail = "Town", point = Point(0.0, 0.0))

    @Test
    fun theStreetTypedGoesFirstAlsoWithoutItsAccents() {
        val found = listOf("Viaduto do Chá", "Viaduto do Glicério", "Rua Glicério", "Viaduto do Glicério Novo").map(::street)

        assertEquals(
            listOf("Viaduto do Glicério", "Viaduto do Glicério Novo", "Viaduto do Chá", "Rua Glicério"),
            found.namedFirst(" viaduto do glicerio ").map { it.name },
        )
        assertEquals(found, found.namedFirst("bridge"))
    }
}
