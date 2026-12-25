package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RoadRulesKeeperTest {
    @get:Rule val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())
    private val route = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList(), id = "a")
    private val state = MutableStateFlow(UiState(route = route, preferences = Preferences(onlineLookups = true)))
    private val asked = mutableListOf<String>()
    private val taken = mutableListOf<String>()
    private var answer: ByteArray? = "rules".toByteArray()
    private var verdict = RulesTaken.Taken

    /** Young for a file written during the test, whatever the clock of the machine says. */
    private var now = System.currentTimeMillis()

    private val keeper by lazy {
        RoadRulesKeeper(
            state,
            StandardTestDispatcher(scope.testScheduler),
            ask = { query ->
                asked += query
                answer
            },
            core =
                RoadRulesCore(
                    query = { "query" },
                    take = { _, bytes ->
                        taken += String(bytes)
                        verdict
                    },
                ),
            folder = File(disk.root, ROAD_RULES),
            wallClock = { now },
        )
    }

    private val kept get() = File(disk.root, "$ROAD_RULES/a.json")

    @Test
    fun theAnswerIsKeptWithTheRouteAndNotAskedAgain() =
        scope.runTest {
            keeper.fetch(route)
            keeper.fetch(route)

            assertEquals(listOf("query"), asked)
            assertEquals(listOf("rules", "rules"), taken)
            assertTrue(kept.isFile)
        }

    @Test
    fun nothingIsSentWithoutConsentOrWithBothSwitchesOff() =
        scope.runTest {
            state.value = state.value.copy(preferences = Preferences(onlineLookups = false))
            keeper.fetch(route)
            state.value =
                state.value.copy(
                    preferences =
                        Preferences(
                            onlineLookups = true,
                            timedLimits = false,
                            lowEmissionAlerts = false,
                            schoolAlerts = false,
                            tollAlerts = false,
                        ),
                )
            keeper.fetch(route)

            assertEquals(emptyList<String>(), asked)
        }

    @Test
    fun anOldAnswerServesWhenTheServiceGivesNothing() =
        scope.runTest {
            kept.parentFile?.mkdirs()
            kept.writeText("old")
            now += 31L * 24 * 60 * 60 * 1000
            answer = null

            keeper.fetch(route)

            assertEquals(listOf("query"), asked)
            assertEquals(listOf("old"), taken)
        }

    @Test
    fun theAnswerOfAVersionBeforeServesUntilThatRouteHasANewOne() =
        scope.runTest {
            val before = File(disk.root, "road-rules").apply { mkdirs() }
            val mine = File(before, "a.json").apply { writeText("before") }
            val other = File(before, "b.json").apply { writeText("other") }
            state.value = state.value.copy(preferences = Preferences(onlineLookups = false))
            keeper.fetch(route)

            assertEquals(listOf("before"), taken)
            assertTrue(mine.isFile && other.isFile)

            state.value = state.value.copy(preferences = Preferences(onlineLookups = true))
            keeper.fetch(route)

            assertEquals(listOf("before", "rules"), taken)
            assertTrue(!mine.exists() && other.isFile)
        }

    @Test
    fun anAnswerTheCoreRefusesIsNotKept() =
        scope.runTest {
            verdict = RulesTaken.Refused

            keeper.fetch(route)

            assertTrue(!kept.exists())
        }

    @Test
    fun onlyAServiceThatGaveNothingIsToBeAskedAgain() =
        scope.runTest {
            answer = null
            assertTrue(!keeper.fetch(route))
            answer = "rules".toByteArray()
            assertTrue(keeper.fetch(route))
            assertTrue(keeper.fetch(route))

            state.value = state.value.copy(preferences = Preferences(onlineLookups = false))
            kept.delete()
            assertTrue(keeper.fetch(route))
        }
}
