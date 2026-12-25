package app.drawnway.ui

import app.drawnway.RoadPlan
import app.drawnway.UiState
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSheetTest {
    private val sheet = HomeSheet(TestScope()).apply { rangePx = 500f }

    @Test
    fun thePanelIsPulledNoFurtherThanItsRangeAndSaysHowMuchItTook() {
        assertEquals(200f, sheet.drag(200f), 0f)
        assertEquals(300f, sheet.drag(400f), 0f)
        assertEquals(500f, sheet.pulledPx, 0f)
        sheet.takenPx = 500f
        assertEquals(-500f, sheet.drag(-900f), 0f)
        assertEquals(0f, sheet.pulledPx, 0f)
    }

    @Test
    fun aPanelWithLittleToListComesDownFromWhereItIsSeen() {
        sheet.drag(500f)
        // It only had content for 100 of the 500: the first pixels down must move it already.
        sheet.takenPx = 100f
        sheet.drag(-40f)
        assertEquals(60f, sheet.pulledPx, 0f)
    }

    @Test
    fun theMapKeepsMoreRoomWhileAWayIsPickedThanUnderTheSearch() {
        assertTrue(UiState(plan = RoadPlan(choosing = true)).mapRoom() > UiState().mapRoom())
    }
}
