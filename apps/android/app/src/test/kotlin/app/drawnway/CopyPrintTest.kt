package app.drawnway

import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.voice.VoicePacksState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CopyPrintTest {
    @Test
    fun `a route changed under the same name calls for a new copy`() {
        val route = SavedRoute(id = "a", name = "Work", lengthMeters = 1_000.0, turns = 2, addedAtMillis = 1)

        val before = copyPrint(UiState(saved = listOf(route)))

        assertNotEquals(before, copyPrint(UiState(saved = listOf(route.copy(lengthMeters = 1_200.0)))))
    }

    @Test
    fun `a drive planned and an own mark call for a new copy`() =
        runTest {
            val states = MutableStateFlow(UiState())
            val plans = MutableStateFlow(emptyList<PlannedDrive>())
            val prints = copyPrints(states, MutableStateFlow(VoicePacksState()), plans)
            val before = prints.first()

            plans.value = listOf(PlannedDrive("p", "Coast", timeMillis = 5_000, arrive = false, driveSeconds = 60))
            val planned = prints.first()
            states.value = UiState(ownAlerts = listOf(OwnAlert(1uL, OwnAlertKind.HOLE, 0.0, 0.0, 90.0)))

            assertNotEquals(before, planned)
            assertNotEquals(planned, prints.first())
        }
}
