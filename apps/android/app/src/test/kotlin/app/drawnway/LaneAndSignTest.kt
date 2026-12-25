package app.drawnway

import app.drawnway.core.Carpool
import app.drawnway.core.Lane
import app.drawnway.core.LaneArrow
import app.drawnway.core.LowEmission
import app.drawnway.core.SignStyle
import app.drawnway.core.TollAhead
import app.drawnway.ui.Advice
import app.drawnway.ui.DrawnLane
import app.drawnway.ui.adviceShown
import app.drawnway.ui.laneAngle
import app.drawnway.ui.laneRowOf
import app.drawnway.ui.signStyleShown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class LaneAndSignTest {
    @Test
    fun theLanesToUseKeepTheirArrowApartAndAreCountedFromTheLeft() {
        val lanes =
            listOf(
                Lane(listOf(LaneArrow.LEFT, LaneArrow.THROUGH), useArrow = LaneArrow.LEFT, preferred = true),
                Lane(listOf(LaneArrow.THROUGH), useArrow = null, preferred = false),
                Lane(emptyList(), useArrow = null, preferred = false),
            )
        val row = laneRowOf(lanes)
        assertEquals(DrawnLane(listOf(LaneArrow.THROUGH), LaneArrow.LEFT), row.lanes[0])
        assertEquals(DrawnLane(listOf(LaneArrow.THROUGH), null), row.lanes[1])
        assertEquals(listOf(1), row.usable)
        assertEquals(emptyList<DrawnLane>(), laneRowOf(emptyList()).lanes)
    }

    @Test
    fun aLeftArrowMirrorsItsRightOne() {
        assertEquals(-laneAngle(LaneArrow.RIGHT), laneAngle(LaneArrow.LEFT))
        assertEquals(-laneAngle(LaneArrow.SHARP_RIGHT), laneAngle(LaneArrow.SHARP_LEFT))
        assertEquals(-laneAngle(LaneArrow.SLIGHT_RIGHT), laneAngle(LaneArrow.SLIGHT_LEFT))
    }

    @Test
    fun theSignsOfTheRoadWinThenThoseBesideTheRouteThenThoseOfThePhone() {
        assertEquals(SignStyle.MUTCD, signStyleShown(SignStyle.MUTCD, SignStyle.VIENNA, SignStyle.VIENNA))
        assertEquals(SignStyle.MUTCD, signStyleShown(null, SignStyle.MUTCD, SignStyle.VIENNA))
        assertEquals(SignStyle.MUTCD, signStyleShown(null, null, SignStyle.MUTCD))
        assertEquals(SignStyle.VIENNA, signStyleShown(null, null, null))
    }

    @Test
    fun aZoneAheadComesBeforeTheSunAndTheSunBeforeTheZoneTheVehicleIsIn() {
        val ahead = LowEmission(distanceM = 300.0, name = null)
        val inside = LowEmission(distanceM = 0.0, name = null)
        assertEquals(Advice.Zone(ahead), adviceShown(ahead, sunGlare = true, toll = null))
        assertEquals(Advice.LowSun, adviceShown(inside, sunGlare = true, toll = null))
        assertEquals(Advice.Zone(inside), adviceShown(inside, sunGlare = false, toll = null))
        assertNull(adviceShown(null, sunGlare = false, toll = null))
        assertEquals(Advice.School(90.0), adviceShown(ahead, sunGlare = true, toll = null, schoolM = 90.0))
        // A carpool lane is the least of them, but a zone the driver is already in gives way to it.
        val lane = Carpool(wholeRoad = false, people = 2u)
        assertEquals(Advice.Lane(lane), adviceShown(inside, sunGlare = false, toll = null, carpool = lane))
        assertEquals(Advice.LowSun, adviceShown(null, sunGlare = true, toll = null, carpool = lane))
    }

    @Test
    fun aTollComesBeforeEveryOtherAdvice() {
        val toll = TollAhead(alongM = 900.0, distanceM = 500.0, price = null, asOf = null, own = false)
        assertEquals(Advice.Toll(toll), adviceShown(LowEmission(distanceM = 300.0, name = null), sunGlare = true, toll = toll))
    }

    @Test
    fun theMonthOfAPriceIsWrittenInTheLanguageOfTheAppAndABrokenOneIsNot() {
        assertEquals("3/2026", monthText("2026-03", "M/y", Locale.US))
        assertNull(monthText("soon", "M/y", Locale.US))
    }
}
