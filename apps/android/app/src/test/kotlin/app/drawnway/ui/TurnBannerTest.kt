package app.drawnway.ui

import app.drawnway.core.Sign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class ArrowMirrorTest(
    private val left: Sign,
    private val right: Sign,
) {
    @Test
    fun aLeftSignIsTheMirrorOfItsRightSign() {
        assertEquals(arrowAngle(right), -arrowAngle(left), 0f)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} mirrors {1}")
        fun pairs(): List<Array<Any>> =
            listOf(
                arrayOf(Sign.SHARP_LEFT, Sign.SHARP_RIGHT),
                arrayOf(Sign.LEFT, Sign.RIGHT),
                arrayOf(Sign.SLIGHT_LEFT, Sign.SLIGHT_RIGHT),
                arrayOf(Sign.KEEP_LEFT, Sign.KEEP_RIGHT),
            )
    }
}

class ArrowAngleTest {
    @Test
    fun straightAheadPointsUp() {
        assertEquals(0f, arrowAngle(Sign.STRAIGHT), 0f)
    }

    @Test
    fun aUTurnPointsDown() {
        assertEquals(180f, arrowAngle(Sign.U_TURN), 0f)
    }

    @Test
    fun everySignHasAnAngleWithinAHalfTurn() {
        assertTrue(Sign.entries.all { arrowAngle(it) in -180f..180f })
    }
}
