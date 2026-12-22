package app.drawnway

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeTimerTest {
    @Test
    fun itWakesOnceAtTheMomentAskedForAndALaterAnswerReplacesIt() =
        runTest {
            var wakes = 0
            var now = 0L
            // Time the test lets pass, which is also what the timer's clock reads.
            val pass: suspend (Long) -> Unit = { millis ->
                delay(millis)
                now += millis
            }
            val timer = WakeTimer(this, StandardTestDispatcher(testScheduler), clock = { now.toULong() }) { wakes += 1 }
            timer.arm(1_000u)
            pass(900)
            // A new position moved the moment on, as each one does during a trip.
            timer.arm(1_900u)
            pass(900)
            assertEquals(0, wakes)
            pass(200)
            assertEquals(1, wakes)

            timer.arm(5_000u)
            timer.arm(null)
            pass(10_000)
            assertEquals(1, wakes)
        }

    @Test
    fun aMomentAlreadyPastWakesAtOnce() =
        runTest {
            var wakes = 0
            val timer = WakeTimer(this, StandardTestDispatcher(testScheduler), clock = { 5_000u }) { wakes += 1 }
            timer.arm(1_000u)
            testScheduler.runCurrent()
            assertEquals(1, wakes)
        }
}
