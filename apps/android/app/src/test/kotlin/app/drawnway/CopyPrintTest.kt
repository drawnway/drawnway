package app.drawnway

import org.junit.Assert.assertNotEquals
import org.junit.Test

class CopyPrintTest {
    @Test
    fun `a route changed under the same name calls for a new copy`() {
        val route = SavedRoute(id = "a", name = "Work", lengthMeters = 1_000.0, turns = 2, addedAtMillis = 1)

        val before = copyPrint(UiState(saved = listOf(route)))

        assertNotEquals(before, copyPrint(UiState(saved = listOf(route.copy(lengthMeters = 1_200.0)))))
    }
}
