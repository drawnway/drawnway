package app.drawnway

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val DAY_MS = 24L * 60 * 60 * 1000

@OptIn(ExperimentalCoroutinesApi::class)
class PlateRulesTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())
    private var now = 400 * DAY_MS
    private var asked = 0
    private var published = ready(null)

    /** When the rules read here expire. */
    private var expiresAt: Long? = null

    /** A new one is a new start of the app. Text that starts with "rules" is a rules file. */
    private fun rules() =
        PlateRules(
            folder = File(disk.root, "restrictions"),
            scope = scope.backgroundScope,
            io = StandardTestDispatcher(scope.testScheduler),
            fetch = {
                asked++
                published.await()
            },
            ageOf = { if (it.decodeToString().startsWith("rules")) RulesAge(expiresAt) else null },
            wallClock = { now },
        )

    private fun ready(bytes: ByteArray?) = CompletableDeferred<ByteArray?>().apply { complete(bytes) }

    private fun publish(text: String?) {
        published = ready(text?.encodeToByteArray())
    }

    private suspend fun PlateRules.text(): String? = current()?.decodeToString()

    @Test
    fun aMissingFileIsDownloadedAndKept() =
        scope.runTest {
            publish("rules 1")
            assertEquals("rules 1", rules().text())

            publish("rules 2")
            assertEquals("rules 1", rules().text())
            assertEquals(1, asked)
        }

    @Test
    fun aFileAWeekOldIsDownloadedAgain() =
        scope.runTest {
            publish("rules 1")
            rules().text()
            publish("rules 2")

            now += 6 * DAY_MS
            assertEquals("rules 1", rules().text())
            now += DAY_MS
            assertEquals("rules 2", rules().text())
            assertEquals(2, asked)
        }

    @Test
    fun aRuleThatExpiredAsksForANewerFile() =
        scope.runTest {
            publish("rules 1")
            rules().text()
            publish("rules 2")
            expiresAt = now + DAY_MS

            assertEquals("rules 1", rules().text())
            now += DAY_MS
            assertEquals("rules 2", rules().text())
        }

    @Test
    fun aFailedOrUnreadableDownloadKeepsTheOldFile() =
        scope.runTest {
            publish("rules 1")
            rules().text()
            now += 8 * DAY_MS

            publish(null)
            assertEquals("rules 1", rules().text())
            publish("<html>")
            assertEquals("rules 1", rules().text())
            assertEquals(3, asked)
        }

    @Test
    fun oneStartOfTheAppAsksOnce() =
        scope.runTest {
            publish(null)
            val kept = rules()

            assertNull(kept.text())
            assertNull(kept.text())
            assertEquals(1, asked)
        }

    @Test
    fun aCallerThatGivesUpDoesNotStopTheDownload() =
        scope.runTest {
            published = CompletableDeferred()
            val kept = rules()
            val first = backgroundScope.async { kept.text() }
            runCurrent()
            first.cancel()
            runCurrent()
            published.complete("rules 1".encodeToByteArray())

            assertEquals("rules 1", kept.text())
            assertEquals(1, asked)
        }
}
