package app.drawnway.ui

import app.drawnway.core.AheadPoint
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraAimTest {
    private val state =
        DriveState(
            position = Point(48.8584, 2.2945),
            bearingDeg = 10.0,
            speedKph = 43.0,
            remainingM = 900.0,
            timeLeftS = null,
            next = null,
            speeding = false,
            offRoute = false,
            offRouteByM = null,
            confident = true,
            turnTowardDeg = null,
            camera = null,
            zone = null,
            ahead = null,
        )

    @Test
    fun theCameraAimsAheadWhenTheCoreSaysWhereAndAtThePositionWhenNot() {
        assertEquals(CameraAim(48.8584, 2.2945, 10.0), cameraAim(state))
        val ahead = AheadPoint(Point(48.8585, 2.2946), 25.0)
        assertEquals(CameraAim(48.8585, 2.2946, 25.0), cameraAim(state.copy(ahead = ahead)))
    }
}
