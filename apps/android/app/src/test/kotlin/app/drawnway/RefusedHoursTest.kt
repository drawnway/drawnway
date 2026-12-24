package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedHours
import app.drawnway.core.RefusedPlace
import app.drawnway.ui.weekFrom
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek

private const val HOUR_MS = 3_600_000L

@OptIn(ExperimentalCoroutinesApi::class)
class RefusedHoursTest {
    private val always = RefusedEntry(1u, "A", true, RefusedPlace.Spot(Point(48.86, 2.33)))
    private val timed = always.copy(id = 2u, hours = RefusedHours(127u, 0u, 60u))

    @Test
    fun `a place is refused only within its hours, and lists change at once`() =
        runTest {
            val state = MutableStateFlow(UiState(refused = listOf(always, timed)))
            var holds = false
            backgroundScope.launch { followHours(state, { currentTime }) { _, _ -> holds } }
            runCurrent()
            assertEquals(listOf(always), state.value.refusedNow())

            holds = true
            advanceTimeBy(HOUR_MS)
            assertEquals(listOf(always, timed), state.value.refusedNow())

            holds = false
            state.update { it.copy(refused = listOf(timed)) }
            runCurrent()
            assertEquals(emptyList<RefusedEntry>(), state.value.refusedNow())
        }

    @Test
    fun `the week begins where the region begins it`() {
        assertEquals(DayOfWeek.SUNDAY, weekFrom(DayOfWeek.SUNDAY).first())
        assertEquals(DayOfWeek.SATURDAY, weekFrom(DayOfWeek.SUNDAY).last())
    }
}
