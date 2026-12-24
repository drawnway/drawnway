package app.drawnway.nav

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FirstSightTest {
    private val told = mutableListOf<GpsSight>()

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `a weak signal that stops is told as none`() =
        runTest {
            val sight = FirstSight(backgroundScope, told::add).apply { begin() }
            pass(1_000)
            sight.heard(usable = false)
            pass(9_000)
            assertEquals(listOf(GpsSight.Weak), told)
            pass(1_000)
            assertEquals(listOf(GpsSight.Weak, GpsSight.Silent), told)
        }

    @Test
    fun `a signal that stays weak is not told as none`() =
        runTest {
            val sight = FirstSight(backgroundScope, told::add).apply { begin() }
            repeat(30) {
                pass(1_000)
                sight.heard(usable = false)
            }
            assertEquals(setOf(GpsSight.Weak), told.toSet())
        }

    @Test
    fun `nothing is told after a position a trip can use`() =
        runTest {
            val sight = FirstSight(backgroundScope, told::add).apply { begin() }
            sight.heard(usable = false)
            sight.heard(usable = true)
            pass(60_000)
            assertEquals(listOf(GpsSight.Seen), told)
        }
}
