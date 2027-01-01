package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedException
import app.drawnway.core.RefusedPlace
import app.drawnway.core.StreetStretch
import app.drawnway.core.spotsToAvoid
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun aSpotTakesTheNameOfAPlaceOrRoadAtIt() {
        val beside = listOf(Point(48.86565, 2.3200), Point(48.86565, 2.3225))
        val farther = listOf(Point(48.8658, 2.3200), Point(48.8658, 2.3225))

        assertEquals("Concorde", placeNameAt(listOf(PlacePin(CONCORDE, "Concorde")), CONCORDE))
        assertNull(placeNameAt(listOf(PlacePin(ARC, "Arc")), CONCORDE))
        assertEquals("near", nearestRoadName(listOf("far" to farther, "near" to beside), CONCORDE))
        assertNull(nearestRoadName(listOf("near" to beside), ARC))
    }

    @Test
    fun aKeptStreetCountsOnlyNearTheRouteAndOnce() {
        val rivoli = AvoidedStreet("Rue de Rivoli", listOf(CONCORDE), emptyList())
        val strand = AvoidedStreet("Strand", listOf(LONDON_EYE), emptyList())

        assertEquals(listOf(rivoli), streetsNear(listOf(rivoli, strand), emptyList(), way))
        assertEquals(emptyList<AvoidedStreet>(), streetsNear(listOf(rivoli), listOf(rivoli.copy(missed = listOf(ARC))), way))
    }

    @Test
    fun aMissedStretchGoesToItsStreetOnce() {
        val rivoli = AvoidedStreet("Rue de Rivoli", listOf(CONCORDE), emptyList())
        val quai = AvoidedStreet("Quai", listOf(EIFFEL), emptyList())
        val along = listOf(StreetStretch("Rue de Rivoli", LOUVRE), StreetStretch("Rue de Rivoli", LOUVRE))

        assertEquals(listOf(rivoli.copy(missed = listOf(LOUVRE)), quai), missing(listOf(rivoli, quai), along))
    }

    @Test
    fun anEntryGivenTheNumberOfADeletedOneIsNotLifted() {
        val place = RefusedPlace.Spot(CONCORDE)
        val (first, second) = List(2) { RefusedEntry(it.toUInt() + 1u, null, true, place, null) }
        val both = UiState().withRefused(listOf(first, second)).copy(lifted = setOf(1u, 2u))

        val deleted = both.withRefused(listOf(first))

        assertEquals(setOf(1u), deleted.lifted)
        assertEquals(listOf(second), deleted.withRefused(listOf(first, second)).refusedNow())
    }

    @Test
    fun theSameStreetIsAvoidedOnce() {
        val rivoli = AvoidedStreet("Rue de Rivoli", listOf(CONCORDE), emptyList())

        assertNull(withStreet(listOf(rivoli), rivoli.copy(missed = listOf(ARC))))
        assertNull(withStreet(List(MAX_AVOIDED_STREETS) { rivoli.copy(name = "$it") }, rivoli))
    }

    private val texts = mutableMapOf<String, String>()
    private val state = MutableStateFlow(UiState())

    /** Keeps lists by number, as the texts they are written to. One of another text is damaged. */
    private val core =
        object : RefusedCore {
            val lists = mutableListOf<List<RefusedEntry>>()
            var old: List<RefusedEntry>? = null
            var full = false
            var room = Int.MAX_VALUE

            override fun read(kept: String): List<RefusedEntry> =
                kept.toIntOrNull()?.let(lists::getOrNull) ?: throw RefusedException.Damaged()

            override fun write(entries: List<RefusedEntry>): String {
                if (full || entries.size > room) throw RefusedException.TooManySpots(50u)
                var last = entries.maxOfOrNull { it.id } ?: 0u
                lists += entries.map { if (it.id == 0u) it.copy(id = ++last) else it }
                return "${lists.lastIndex}"
            }

            override fun fromOld(
                spots: String,
                streets: String,
            ): List<RefusedEntry> = old ?: throw RefusedException.Damaged()
        }

    private val kept =
        KeptAvoided(
            object : KeptTexts {
                override fun read(key: String): String? = this@KeptAvoidedTest.texts[key]

                override fun write(texts: Map<String, String?>) =
                    texts.forEach { (key, text) ->
                        if (text == null) this@KeptAvoidedTest.texts.remove(key) else this@KeptAvoidedTest.texts[key] = text
                    }
            },
            core,
            state,
        )

    private fun entry(
        id: UInt,
        place: RefusedPlace,
    ) = RefusedEntry(id, "Name", enabled = true, place = place)

    @Test
    fun whatAnEarlierVersionKeptMovesIntoTheListOnce() {
        texts[OLD_SPOTS_KEY] = "spots"
        texts[OLD_STREETS_KEY] = "streets"
        core.old = listOf(entry(1u, RefusedPlace.Spot(CONCORDE)), entry(2u, RefusedPlace.Street(listOf(LOUVRE), null, false)))

        kept.load()

        assertEquals(setOf(LIST_KEY), texts.keys)
        assertEquals(listOf(KeptSpot(CONCORDE, "Name")), state.value.keptAvoided)
        assertEquals(listOf(AvoidedStreet("Name", listOf(LOUVRE), emptyList())), state.value.keptStreets)

        core.old = null
        kept.load()
        assertEquals(2, state.value.refused.size)
    }

    @Test
    fun whatCannotBeMovedIsLeftAsItWas() {
        texts[OLD_SPOTS_KEY] = "damaged"

        kept.load()
        kept.keep(ARC, null)

        assertEquals("damaged", texts[OLD_SPOTS_KEY])
        assertEquals(listOf(KeptSpot(ARC)), state.value.keptAvoided)
    }

    @Test
    fun aDamagedListIsPutAsideBeforeANewOneTakesItsPlace() {
        texts[LIST_KEY] = "damaged"

        kept.load()
        kept.keep(ARC, null)

        assertEquals("damaged", texts[DAMAGED_KEY])
        assertEquals("0", texts[LIST_KEY])
    }

    @Test
    fun aListIsReadWithTheSpacesAndroidAddsAfterItsEnd() {
        kept.keep(ARC, null)
        texts[LIST_KEY] = texts.getValue(LIST_KEY) + "\n    "

        kept.load()

        assertEquals(listOf(KeptSpot(ARC)), state.value.keptAvoided)
        assertFalse(state.value.refusedLost)
        assertNull(texts[DAMAGED_KEY])
    }

    @Test
    fun aListIsKeptWithNoBreakAtItsEnd() {
        assertEquals("form\t", "form\t\n    ".withoutEndBreak())
    }

    @Test
    fun aListThatCannotBeReadIsSaidToBeLostUntilThereIsANewOne() {
        texts[LIST_KEY] = "damaged"

        kept.load()
        assertEquals(true, state.value.refusedLost)

        kept.keep(ARC, null)
        assertFalse(state.value.refusedLost)
    }

    @Test
    fun aSpotIsKeptOnceAndForgotten() {
        kept.keep(ARC, "Avenue")
        kept.keep(ARC, "Again")
        assertEquals(listOf(KeptSpot(ARC, "Avenue")), state.value.keptAvoided)

        kept.forget(ARC)
        assertEquals(emptyList<RefusedEntry>(), state.value.refused)
    }

    @Test
    fun oneSwitchedOffIsNotAvoidedAndKeepingItAgainSwitchesItOn() {
        kept.save(listOf(entry(1u, RefusedPlace.Spot(ARC)).copy(enabled = false)))
        assertEquals(emptyList<KeptSpot>(), state.value.keptAvoided)

        kept.keep(ARC, null)
        assertEquals(1, state.value.refused.size)
        assertEquals(1, state.value.keptAvoided.size)
    }

    @Test
    fun aPartOfAStreetIsNotAvoidedAsTheWholeOfIt() {
        val part = RefusedPlace.Street(listOf(CONCORDE), listOf(LOUVRE, CONCORDE), false)
        kept.save(listOf(entry(1u, part)))
        val street = AvoidedStreet("Name", listOf(CONCORDE), listOf(ARC))

        assertEquals(emptyList<AvoidedStreet>(), state.value.keptStreets)
        kept.keepStreet(street)
        // What one route missed is not kept.
        assertEquals(listOf(street.copy(missed = emptyList())), state.value.keptStreets)
        kept.forgetStreet(street)
        assertEquals(listOf(part), state.value.refused.map { it.place })
    }

    @Test
    fun aListTheCoreDoesNotTakeChangesNothing() {
        kept.keep(ARC, null)
        core.full = true

        assertFalse(kept.save(emptyList()))
        assertEquals(1, state.value.keptAvoided.size)
        assertEquals("0", texts[LIST_KEY])
    }

    @Test
    fun aBackupAddsWhatIsNotOnTheListYet() {
        kept.keep(CONCORDE, "Concorde")
        val text = requireNotNull(kept.backup())
        kept.forget(CONCORDE)
        assertNull(kept.backup())
        kept.keep(EIFFEL, "Eiffel")
        assertEquals(Kept.All, kept.restore(text))
        assertEquals(Kept.All, kept.restore(text))
        assertEquals(listOf("Eiffel", "Concorde"), state.value.refused.map { it.name })
        assertEquals(Kept.None, kept.restore("damaged"))
    }

    @Test
    fun aBackupWithMorePlacesThanThereIsRoomForBringsWhatFits() {
        listOf(LOUVRE, ARC, EIFFEL).forEach { kept.keep(it, null) }
        val text = requireNotNull(kept.backup())
        kept.save(emptyList())
        core.room = 2
        assertEquals(Kept.Some, kept.restore(text))
        assertEquals(2, state.value.refused.size)
    }
}
