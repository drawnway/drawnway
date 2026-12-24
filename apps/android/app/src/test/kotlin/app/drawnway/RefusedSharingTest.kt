package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedHours
import app.drawnway.core.RefusedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefusedSharingTest {
    private var kept = listOf(spot(1u, "Louvre", 48.8606))
    private var shown: RefusedScreen? = null
    private var told: RefusedMessage? = null
    private val sharing =
        RefusedSharing(
            entries = { kept },
            save = {
                kept = it
                true
            },
            show = { shown = it },
            tell = { told = it },
        )

    /** The number is one the driver's own list has too. */
    private val given = listOf(spot(1u, "Opera", 48.8719).copy(hours = RefusedHours(127u, 1_320u, 360u)), spot(2u, "Bastille", 48.8532))

    @Test
    fun nothingOfAListOpenedIsAddedBeforeAYes() {
        val before = kept
        sharing.offer(given)

        assertEquals(before, kept)
        val picking = (shown as RefusedScreen.Pick).picking
        assertEquals(given, picking.chosen)

        sharing.add(picking)
        assertEquals(listOf("Louvre", "Opera", "Bastille"), kept.map { it.name })
        assertEquals(given.first().hours, kept[1].hours)
        assertEquals(RefusedMessage.Saved, told)
    }

    @Test
    fun whatIsLeftOutIsNotAdded() {
        sharing.offer(given)
        sharing.pick((shown as RefusedScreen.Pick).picking, 0)
        sharing.add((shown as RefusedScreen.Pick).picking)

        assertEquals(listOf("Louvre", "Bastille"), kept.map { it.name })
    }

    @Test
    fun whatIsThereAlreadyIsNotOfferedAndAFileThatIsNoListIsTold() {
        sharing.offer(kept)
        assertNull(shown)
        assertEquals(RefusedMessage.AlreadyThere, told)

        sharing.offer(null)
        assertNull(shown)
        assertEquals(RefusedMessage.NotAList, told)
    }

    @Test
    fun whatFindsNoRoomIsTold() {
        kept = List(RefusedKind.Spot.max) { spot(it.toUInt() + 1u, "Spot $it", 40.0 + it / 100.0) }
        val before = kept
        sharing.offer(given)
        sharing.add((shown as RefusedScreen.Pick).picking)

        assertEquals(before, kept)
        assertTrue(told is RefusedMessage.Full)
    }

    private fun spot(
        id: UInt,
        name: String,
        lat: Double,
    ) = RefusedEntry(id, name, enabled = true, place = RefusedPlace.Spot(Point(lat, 2.33)))
}
