package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.StreetStretch
import org.junit.Assert.assertEquals
import org.junit.Test

// Public places of Paris.
private val LOUVRE = Point(48.8606, 2.3376)
private val CONCORDE = Point(48.8656, 2.3212)

class AvoidedEndsTest {
    private val rivoli = street(1u, "Rue de Rivoli")
    private val other = street(2u, "Rue Royale")

    @Test
    fun `only a street the route ends on is asked about`() {
        val along = listOf(StreetStretch("Rue de Rivoli", LOUVRE, ends = true), StreetStretch("Rue Royale", CONCORDE))

        assertEquals(listOf<UInt?>(1u), listOf(rivoli, other).streetsAtEnds(along, listOf(LOUVRE)).map { it.refused })
        assertEquals(emptyList<Entered>(), listOf(rivoli.copy(enabled = false)).streetsAtEnds(along, listOf(LOUVRE)))
    }

    @Test
    fun `a long street kept as one point is asked about far along it`() {
        val far = Point(48.8606, 2.3676)
        val along = listOf(StreetStretch("Rue de Rivoli", far, ends = true))

        assertEquals(listOf<UInt?>(1u), listOf(rivoli).streetsAtEnds(along, listOf(far)).map { it.refused })
    }

    @Test
    fun `a street of the same name in another town is not asked about`() {
        val along = listOf(StreetStretch("Rue de Rivoli", LOUVRE, ends = true))
        val elsewhere = RefusedEntry(9u, "Rue de Rivoli", true, RefusedPlace.Street(listOf(Point(45.76, 4.83)), null, false))

        assertEquals(listOf<UInt?>(1u), listOf(elsewhere, rivoli).streetsAtEnds(along, listOf(LOUVRE)).map { it.refused })
    }

    @Test
    fun `a part of a street is asked about when the place is on it`() {
        val part = street(3u, "Rue de Rivoli", listOf(LOUVRE, CONCORDE))

        assertEquals(1, listOf(part).streetsAtEnds(emptyList(), listOf(LOUVRE)).size)
        assertEquals(0, listOf(part).streetsAtEnds(emptyList(), listOf(Point(48.8738, 2.2950))).size)
    }

    @Test
    fun `a street is looked at only when a place can be on it`() {
        assertEquals(listOf(rivoli), listOf(rivoli).thatHold(listOf(Point(48.8610, 2.3350))))
        assertEquals(emptyList<RefusedEntry>(), listOf(rivoli).thatHold(listOf(Point(48.8738, 2.2950))))
        assertEquals(emptyList<RefusedEntry>(), listOf(rivoli.copy(enabled = false)).thatHold(listOf(LOUVRE)))
    }

    @Test
    fun `a yes lifts it for the trip, and a no is not asked again`() {
        val asked = UiState(refused = listOf(rivoli)).withEnds(listOf(Entered(ProblemKind.REFUSED_STREET, "Rue de Rivoli", 1u)))
        assertEquals(1, asked.endsOn.size)

        val allowed = asked.endsAllowed()
        assertEquals(emptyList<RefusedEntry>(), allowed.refusedNow())
        assertEquals(listOf(rivoli), allowed.refused)

        val kept = asked.endsKept()
        assertEquals(listOf(rivoli), kept.refusedNow())
        assertEquals(emptyList<Entered>(), kept.withEnds(asked.endsOn).endsOn)
    }

    private fun street(
        id: UInt,
        name: String,
        part: List<Point>? = null,
    ) = RefusedEntry(id, name, enabled = true, place = RefusedPlace.Street(listOf(LOUVRE), part, false))

    @Test
    fun theQuestionOfTheRouteWantedBeforeGoesWhenAnotherOpens() {
        val asked = UiState(refused = listOf(rivoli)).withEnds(listOf(Entered(ProblemKind.REFUSED_STREET, "Rue de Rivoli", 1u)))

        assertEquals(1, asked.endsOn.size)
        assertEquals(emptyList<Entered>(), asked.loading()?.endsOn)
    }
}
