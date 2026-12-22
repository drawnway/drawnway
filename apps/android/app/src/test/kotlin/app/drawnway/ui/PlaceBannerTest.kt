package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceBannerTest {
    @Test
    fun theArrowTurnsFromTheWayTheVehiclePoints() {
        // The place is due east. Driving north it is a quarter turn to the right.
        assertEquals(90f, turnTo(towardDeg = 90.0, headingDeg = 0.0), TINY)
        // Driving east it is straight ahead, and driving south it is to the left.
        assertEquals(0f, turnTo(towardDeg = 90.0, headingDeg = 90.0), TINY)
        assertEquals(270f, turnTo(towardDeg = 90.0, headingDeg = 180.0), TINY)
        // Across north the turn does not go the long way round.
        assertEquals(20f, turnTo(towardDeg = 10.0, headingDeg = 350.0), TINY)
        assertEquals(340f, turnTo(towardDeg = 350.0, headingDeg = 10.0), TINY)
    }

    @Test
    fun theSideSaidIsTheQuarterThePlaceIsIn() {
        assertEquals(Side.Ahead, sideOf(0f))
        assertEquals(Side.Ahead, sideOf(44f))
        assertEquals(Side.Right, sideOf(45f))
        assertEquals(Side.Right, sideOf(134f))
        assertEquals(Side.Behind, sideOf(180f))
        assertEquals(Side.Left, sideOf(270f))
        assertEquals(Side.Ahead, sideOf(316f))
        assertEquals(Side.Ahead, sideOf(359.9f))
    }

    @Test
    fun theArrowMovesInStepsAndNeverShowsAFullTurn() {
        assertEquals(90f, arrowStep(91.9f), TINY)
        assertEquals(95f, arrowStep(93f), TINY)
        assertEquals(0f, arrowStep(359f), TINY)
    }

    private companion object {
        const val TINY = 0.001f
    }
}
