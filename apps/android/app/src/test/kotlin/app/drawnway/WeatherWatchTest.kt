package app.drawnway

import app.drawnway.core.DriveState
import app.drawnway.core.Forecast
import app.drawnway.core.Point
import app.drawnway.core.WeatherAhead
import app.drawnway.core.WeatherKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

private const val LENGTH_M = 10_000.0

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherWatchTest {
    private val route =
        LoadedRoute(
            name = null,
            lengthMeters = LENGTH_M,
            turns = 0,
            line = listOf(Point(0.0, 0.0), Point(0.0, 0.09)),
            along = listOf(0.0, LENGTH_M),
            load = 1uL,
            seconds = 1_000.0,
        )
    private val rain = WeatherAhead(WeatherKind.HEAVY_RAIN, fromM = 1_000.0, certainM = 1_500.0, toM = 2_000.0, atUnix = 0L)

    private fun driving(on: Boolean) = UiState(phase = Phase.Driving, route = route, preferences = Preferences(weatherAhead = on))

    private fun left(remainingM: Double) =
        DriveState(
            position = Point(0.0, 0.0),
            bearingDeg = 0.0,
            speedKph = 40.0,
            remainingM = remainingM,
            timeLeftS = null,
            next = null,
            turnTowardDeg = null,
            speeding = false,
            camera = null,
            zone = null,
            ahead = null,
            offRoute = false,
            offRouteByM = 0.0,
            confident = true,
            reroutes = false,
        )

    private class Asked(
        val seconds: Double?,
        val start: Point,
        val end: Point,
    )

    private inner class Watched(
        scope: TestScope,
        on: Boolean,
        var answers: Boolean = true,
    ) {
        val state = MutableStateFlow(driving(on))
        val drive = MutableStateFlow<DriveState?>(null)
        val asked = mutableListOf<Asked>()
        val told = mutableListOf<List<WeatherAhead>>()

        init {
            val watch =
                WeatherWatch(
                    state,
                    drive,
                    forecast = { line, seconds ->
                        asked += Asked(seconds, line.first(), line.last())
                        Forecast(listOf(rain), null).takeIf { answers }
                    },
                    tell = { told += it },
                )
            scope.backgroundScope.launch { watch.follow() }
            scope.runCurrent()
        }
    }

    @Test
    fun `with the switch off nothing is asked`() =
        runTest {
            val watched = Watched(this, on = false)

            watched.drive.value = left(LENGTH_M)
            advanceTimeBy(2 * WEATHER_EVERY_MS)

            assertEquals(0, watched.asked.size)
            assertEquals(0, watched.told.size)
        }

    @Test
    fun `it is asked at the start and again after half an hour`() =
        runTest {
            val watched = Watched(this, on = true)
            watched.drive.value = left(LENGTH_M)
            runCurrent()
            assertEquals(1, watched.asked.size)

            advanceTimeBy(WEATHER_EVERY_MS - 1)
            assertEquals(1, watched.asked.size)
            advanceTimeBy(2)
            assertEquals(2, watched.asked.size)
        }

    @Test
    fun `a failure tells nothing and is tried again soon`() =
        runTest {
            val watched = Watched(this, on = true, answers = false)
            watched.drive.value = left(LENGTH_M)
            runCurrent()
            assertEquals(0, watched.told.size)

            watched.answers = true
            advanceTimeBy(WEATHER_AGAIN_MS + 1)

            assertEquals(1, watched.told.size)
        }

    @Test
    fun `the line still ahead is asked about and the answer counts from the start of the route`() =
        runTest {
            val watched = Watched(this, on = true)

            watched.drive.value = left(LENGTH_M * 0.75)
            runCurrent()

            val asked = watched.asked.single()
            assertEquals(750.0, asked.seconds!!, 0.001)
            assertEquals(0.0225, asked.start.lng, 1e-9)
            assertEquals(listOf(rain.copy(fromM = 3_500.0, certainM = 4_000.0, toM = 4_500.0)), watched.told.single())
        }

    @Test
    fun `of a long route only the near part is asked about`() =
        runTest {
            val watched = Watched(this, on = false)
            val long =
                route.copy(
                    lengthMeters = 1_000_000.0,
                    line = listOf(Point(0.0, 0.0), Point(0.0, 5.0), Point(0.0, 10.0)),
                    along = listOf(0.0, 500_000.0, 1_000_000.0),
                    seconds = 100_000.0,
                )
            watched.state.value = driving(true).copy(route = long)
            runCurrent()
            watched.drive.value = left(600_000.0)
            runCurrent()

            val asked = watched.asked.single()
            assertEquals(4.0, asked.start.lng, 1e-9)
            assertEquals(5.5, asked.end.lng, 1e-9)
            assertEquals(15_000.0, asked.seconds!!, 0.001)
        }

    @Test
    fun `it stops with the trip`() =
        runTest {
            val watched = Watched(this, on = true)
            watched.drive.value = left(LENGTH_M)
            runCurrent()

            watched.state.value = watched.state.value.copy(phase = Phase.Ready)
            advanceTimeBy(2 * WEATHER_EVERY_MS)

            assertEquals(1, watched.asked.size)
        }
}
