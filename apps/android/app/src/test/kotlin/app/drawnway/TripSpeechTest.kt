package app.drawnway

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripSpeechTest {
    @Test
    fun arrivalWaitsForTheLastPromptEvenWithoutAScreen() =
        runTest {
            val speech = TripSpeech()
            speech.started(1u)
            val release = launch { speech.awaitIdle() }
            testScheduler.runCurrent()
            assertFalse(release.isCompleted)

            // The first callback made the core issue the queued arrival prompt.
            speech.started(2u)
            speech.finished(1u)
            testScheduler.runCurrent()
            assertFalse(release.isCompleted)
            speech.finished(2u)
            testScheduler.runCurrent()
            assertTrue(release.isCompleted)
        }

    @Test
    fun aMissingEngineCallbackCannotKeepTheServiceAliveForever() =
        runTest {
            val speech = TripSpeech()
            speech.started(1u)
            val release = launch { speech.awaitIdle() }
            delay(15_001)
            assertTrue(release.isCompleted)
        }

    @Test
    fun noSpeechNeedsNoGracePeriod() =
        runTest {
            val release = launch { TripSpeech().awaitIdle() }
            testScheduler.runCurrent()
            assertTrue(release.isCompleted)
        }
}
