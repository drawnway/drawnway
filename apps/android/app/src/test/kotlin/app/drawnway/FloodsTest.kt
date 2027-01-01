package app.drawnway

import app.drawnway.core.DriveState
import app.drawnway.core.FloodPlace
import app.drawnway.core.FloodStretch
import app.drawnway.core.Floods
import app.drawnway.core.Forecast
import app.drawnway.core.OfficialWarning
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.WarningLevel
import app.drawnway.core.WarningSource
import app.drawnway.core.Warnings
import app.drawnway.core.WeatherAhead
import app.drawnway.core.WeatherKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Along the equator, one hundredth of a degree is about 1,113 m.
private const val LENGTH_M = 11_132.0
private val LINE = List(11) { Point(0.0, it * 0.01) }
private const val PLACE =
    """{"name":"Somebody","site":"https://example.org/","licence":"x","date":"2026-12-01",
    "lines":[[[0.0,0.031],[0.0,0.034]]],"areas":[]}"""

private val NOTHING_AROUND = FloodCore({ null }, { _, _ -> })

@OptIn(ExperimentalCoroutinesApi::class)
class FloodsTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val scope = TestScope(StandardTestDispatcher())
    private var preferences = Preferences(onlineLookups = true, weatherAhead = true)
    private var rain: Forecast? = Forecast(emptyList(), null)
    private var official: Warnings? = null
    private val asked = mutableListOf<String>()
    private var place = PLACE

    private val finder by lazy {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val files =
            TileFiles(
                disk.root.resolve("floods"),
                dispatcher,
                fetch = { path ->
                    asked += path
                    // The tile at the place where the equator meets Greenwich.
                    (if (path == "tiles.txt") listOf("osm/64/64", "other/64/64", "osm/1/1").joinToString("\n") else place).toByteArray()
                },
                mayAsk = { preferences.onlineLookups },
                wallClock = System::currentTimeMillis,
                tileName = Regex("""[a-z]+/\d+/\d+"""),
            )
        val weather =
            RouteWeather(
                forecast = { _, _ -> rain.also { asked += "forecast" } },
                warnings = { _, _ -> official.also { asked += "warnings" } },
                openWarnings = { _, _ -> official.also { asked += "open warnings" } },
            )
        FloodFinder(weather, files, { preferences }, dispatcher, notRead = {})
    }

    private val way = FloodWay(LINE, 1_000.0, LENGTH_M)

    @Test
    fun withNoHeavyRainNoPlaceIsAskedForOrShown() =
        scope.runTest {
            val found = checkNotNull(finder.on(listOf(way))).single()

            assertEquals(emptyList<FloodStretch>(), found.floods.ahead)
            assertEquals(listOf("forecast", "warnings"), asked)
        }

    @Test
    fun inHeavyRainThePlacesOfEverySourceAreFound() =
        scope.runTest {
            rain = Forecast(listOf(heavy(0.0, LENGTH_M)), null)
            val found = checkNotNull(finder.on(listOf(way))).single()

            assertEquals(1, found.floods.ahead.size)
            assertEquals(
                3_451.0,
                found.floods.ahead
                    .single()
                    .fromM,
                60.0,
            )
            assertEquals(listOf("tiles.txt", "osm/64/64.json", "other/64/64.json"), asked.filter { "/" in it || "." in it })
            assertEquals(true, found.byForecast)
        }

    @Test
    fun aFileThatCannotBeReadIsAskedForAgain() =
        scope.runTest {
            rain = Forecast(listOf(heavy(0.0, LENGTH_M)), null)
            place = "{"
            assertNull(finder.on(listOf(way)))
            place = PLACE

            assertEquals(
                1,
                checkNotNull(finder.on(listOf(way)))
                    .single()
                    .floods.ahead.size,
            )
        }

    @Test
    fun rainOnAnotherPartOfTheWayTellsOfNothing() =
        scope.runTest {
            rain = Forecast(listOf(heavy(8_000.0, LENGTH_M)), null)

            assertEquals(emptyList<FloodStretch>(), checkNotNull(finder.on(listOf(way))).single().floods.ahead)
        }

    @Test
    fun withoutLeaveToSendPlacesOnlyTheOpenWarningsAreAsked() =
        scope.runTest {
            preferences = preferences.copy(weatherAhead = false)
            official = Warnings(listOf(warning(floods = true)), true)
            val found = checkNotNull(finder.on(listOf(way))).single()

            assertEquals(1, found.floods.ahead.size)
            assertEquals(listOf(WarningSource.INMET), found.agencies)
            assertEquals(false, found.byForecast)
            assertEquals("open warnings", asked.first())
            assertEquals(false, "forecast" in asked || "warnings" in asked)
        }

    @Test
    fun aWayBesideOneThatNoServiceCoversIsStillAskedAbout() =
        scope.runTest {
            finder.on(listOf(way, FloodWay(LINE, 1_100.0, LENGTH_M)))

            assertEquals(listOf("forecast", "warnings", "open warnings"), asked)
        }

    @Test
    fun aListThatCannotBeReadIsAskedForOnceForAllTheWays() =
        scope.runTest {
            preferences = preferences.copy(weatherAhead = false)
            official = Warnings(emptyList(), false, listOf(0u))
            finder.on(listOf(way, FloodWay(LINE, 1_100.0, LENGTH_M)))

            assertEquals(listOf("open warnings"), asked)
        }

    @Test
    fun aWarningOfSomethingElseTellsOfNothing() =
        scope.runTest {
            official = Warnings(listOf(warning(floods = false)), true)

            assertEquals(emptyList<FloodStretch>(), checkNotNull(finder.on(listOf(way))).single().floods.ahead)
        }

    @Test
    fun dryByHalfAnAnswerIsNotKnownToBeDry() =
        scope.runTest {
            rain = null
            official = Warnings(emptyList(), true)
            assertNull(finder.on(listOf(way)))
            rain = Forecast(emptyList(), null)
            official = Warnings(emptyList(), false)
            assertNull(finder.on(listOf(way)))
            rain = Forecast(emptyList(), knownToM = 5_000.0)
            official = Warnings(emptyList(), true)
            assertNull(finder.on(listOf(way)))
            // One half that tells of rain is enough.
            official = Warnings(listOf(warning(floods = true)), false)
            assertEquals(
                1,
                checkNotNull(finder.on(listOf(way)))
                    .single()
                    .floods.ahead.size,
            )
        }

    @Test
    fun withNoAnswerOrNoLeaveNothingIsKnown() =
        scope.runTest {
            rain = null
            assertNull(finder.on(listOf(way)))
            preferences = preferences.copy(onlineLookups = false)
            asked.clear()
            assertNull(finder.on(listOf(way)))
            assertEquals(emptyList<String>(), asked)
        }

    @Test
    fun duringATripTheCoreIsToldAlongTheWholeRouteAndTheMapShowsIt() =
        scope.runTest {
            val route =
                LoadedRoute(null, LENGTH_M, 0, LINE, along = LINE.map { it.lng / 0.1 * LENGTH_M }, load = 1uL)
            val state = MutableStateFlow(UiState(phase = Phase.Driving, route = route, preferences = preferences))
            val drive = MutableStateFlow<DriveState?>(null)
            val told = mutableListOf<List<FloodStretch>>()
            var answers = true
            val watch =
                FloodWatch(state, drive, { ways ->
                    listOf(WayFloods(ways.single().line, wetAt(1_000.0))).takeIf { answers }
                }, { told += it }, NOTHING_AROUND)
            backgroundScope.launch { watch.follow() }
            runCurrent()
            drive.value = left(LENGTH_M - 5_000.0)
            runCurrent()

            assertEquals(listOf(listOf(FloodStretch(6_000.0, 6_300.0))), told)
            assertEquals(
                told.single(),
                state.value.floodsNow
                    ?.floods
                    ?.ahead,
            )

            // With no answer what is known stays.
            answers = false
            advanceTimeBy(WEATHER_EVERY_MS + 1)
            assertEquals(1, told.size)
            assertNotNull(state.value.floodsNow)
            // And the driver who turns it off sees it no longer.
            state.value = state.value.copy(preferences = preferences.copy(floodAlerts = false))
            assertNull(state.value.floodsNow)
            runCurrent()
            assertEquals(emptyList<FloodStretch>(), told.last())
        }

    @Test
    fun aNewWayKeepsOffTheFloodsOnlyUntilTheRainIsOver() =
        scope.runTest {
            val route = LoadedRoute(null, LENGTH_M, 0, LINE, along = LINE.map { it.lng / 0.1 * LENGTH_M }, load = 1uL)
            val plan = RoadPlan(floods = listOf(FloodPlace(LINE, false, 0u, LINE)))
            val state = MutableStateFlow(UiState(phase = Phase.Driving, route = route, plan = plan, preferences = preferences))
            val drive = MutableStateFlow<DriveState?>(null)
            var wet = true
            var wetThere = true
            var wetSoon = true
            val dry = Floods(emptyList(), 0.0, emptyList(), emptyList(), emptyList())
            val watch =
                FloodWatch(state, drive, { ways ->
                    val there = ways.single().line == LINE
                    listOf(
                        WayFloods(ways.single().line, dry, wet = if (there) wetThere || (wetSoon && ways.single().seconds == 1.0) else wet),
                    )
                }, {}, NOTHING_AROUND)
            backgroundScope.launch { watch.follow() }
            runCurrent()
            drive.value = left(LENGTH_M - 5_000.0)
            runCurrent()
            // The way driven is dry because it goes around them.
            assertEquals(1, state.value.plan.floods.size)

            // So may be one that is far from the rain.
            wet = false
            advanceTimeBy(WEATHER_EVERY_MS + 1)
            assertEquals(1, state.value.plan.floods.size)

            // One of them may be reached before the rain there is over.
            wetThere = false
            advanceTimeBy(WEATHER_EVERY_MS + 1)
            assertEquals(1, state.value.plan.floods.size)

            wetSoon = false
            advanceTimeBy(WEATHER_EVERY_MS + 1)
            assertEquals(0, state.value.plan.floods.size)
        }

    @Test
    fun beforeATripTheRouteLookedAtIsTheOneShown() =
        scope.runTest {
            val choices = List(2) { RoadChoice(byteArrayOf(it.toByte()), LINE.toList(), 60.0, LENGTH_M, false, false, emptyList()) }
            val state = MutableStateFlow(UiState(plan = RoadPlan(choices = choices, choosing = true), preferences = preferences))
            val lines = mutableListOf<List<Point>>()
            val watch =
                FloodWatch(state, MutableStateFlow(null), { ways ->
                    lines += ways.single().line
                    listOf(WayFloods(ways.single().line, wetAt(1_000.0)))
                }, { error("no trip") }, NOTHING_AROUND)
            backgroundScope.launch { watch.follow() }
            runCurrent()
            assertNotNull(state.value.floodsNow)

            state.value = state.value.copy(plan = state.value.plan.picking(1))
            assertNull(state.value.floodsNow)
            runCurrent()
            assertNotNull(state.value.floodsNow)
            assertEquals(2, lines.size)
        }

    @Test
    fun aDemoIsNotLookedIntoAndADriveWithNoRouteShowsNothingOfTheRouteBefore() {
        val route = LoadedRoute(null, LENGTH_M, 0, LINE)
        val driving = UiState(phase = Phase.Driving, route = route, preferences = preferences, floods = WayFloods(LINE, wetAt(0.0)))

        assertNotNull(driving.floodsNow)
        assertNull(driving.copy(demo = true).floodsNow)
        assertNull(driving.copy(freeDrive = true).floodsNow)
        assertNull(driving.copy(phase = Phase.Arrived).floodsNow)
    }

    @Test
    fun withNoRouteWhatFloodsAroundIsShownAndHandedToTheCoreUntilTheRainOrTheDriveIsOver() =
        scope.runTest {
            val state = MutableStateFlow(UiState(phase = Phase.Driving, freeDrive = true, preferences = preferences))
            val drive = MutableStateFlow<DriveState?>(left(0.0))
            val place = FloodPlace(LINE, false, 0u, LINE)
            var places = listOf(place)
            var due: Point? = LINE.first()
            val lines = mutableListOf<List<Point>>()
            val taken = mutableListOf<Pair<List<FloodPlace>, Point?>>()
            val watch =
                FloodWatch(
                    state,
                    drive,
                    { ways ->
                        lines += ways.single().line
                        val found = Floods(emptyList(), 0.0, emptyList(), places, emptyList())
                        listOf(WayFloods(ways.single().line, found))
                    },
                    { error("no route") },
                    FloodCore({ due }, { found, at ->
                        taken += found to at
                        due = null
                    }),
                )
            backgroundScope.launch { watch.follow() }
            runCurrent()
            assertEquals(listOf(listOf(place) to LINE.first()), taken)
            assertEquals(
                listOf(place),
                state.value.floodsNow
                    ?.floods
                    ?.places,
            )
            assertEquals(LINE.first(), lines.single().first())

            // One look serves while the core wants no other.
            advanceTimeBy(WEATHER_AGAIN_MS + 1)
            assertEquals(1, taken.size)
            due = LINE.last()
            drive.value = left(1.0)
            runCurrent()
            assertEquals(LINE.last(), taken.last().second)

            // Where the vehicle stands, the rain is asked about again, and takes the places with it.
            places = emptyList()
            advanceTimeBy(WEATHER_EVERY_MS + 1)
            assertEquals(3, taken.size)
            assertNull(state.value.floodsNow)

            state.value = state.value.copy(phase = Phase.Idle, freeDrive = false)
            runCurrent()
            assertEquals(4, taken.size)
            assertEquals(emptyList<FloodPlace>(), taken.last().first)
        }

    @Test
    fun withNoRouteASwitchTurnedOffAndOnHasThePlacesLookedForAgainAtOnce() =
        scope.runTest {
            val state = MutableStateFlow(UiState(phase = Phase.Driving, freeDrive = true, preferences = preferences))
            val place = FloodPlace(LINE, false, 0u, LINE)
            // As the core: wanted until handed over, and again once forgotten.
            var held: Point? = null
            val handed = mutableListOf<Point?>()
            val core = FloodCore({ LINE.first().takeIf { held == null } }, { _, at -> handed += at.also { held = it } })
            val found = Floods(emptyList(), 0.0, emptyList(), listOf(place), emptyList())
            var looks = 0
            val find: suspend (List<FloodWay>) -> List<WayFloods> = { ways ->
                looks++
                listOf(WayFloods(ways.single().line, found))
            }
            backgroundScope.launch { FloodWatch(state, MutableStateFlow(left(0.0)), find, {}, core).follow() }
            runCurrent()
            assertNotNull(state.value.floodsNow)

            state.value = state.value.copy(preferences = preferences.copy(onlineLookups = false))
            runCurrent()
            assertNull(state.value.floodsNow)
            assertNull(held)
            state.value = state.value.copy(preferences = preferences)
            runCurrent()
            assertNotNull(state.value.floodsNow)

            state.value = state.value.copy(preferences = preferences.copy(weatherAhead = !preferences.weatherAhead))
            runCurrent()
            assertNotNull(state.value.floodsNow)
            assertEquals(3, looks)
            assertEquals(listOf(LINE.first(), null, LINE.first(), null, LINE.first()), handed)
        }

    @Test
    fun withNoRouteAndNoAnswerItIsAskedAgainSoon() =
        scope.runTest {
            val state = MutableStateFlow(UiState(phase = Phase.Driving, freeDrive = true, preferences = preferences))
            var asks = 0
            val watch =
                FloodWatch(
                    state,
                    MutableStateFlow(left(0.0)),
                    {
                        asks++
                        null
                    },
                    {},
                    FloodCore({ LINE.first() }, { _, _ -> error("nothing found") }),
                )
            backgroundScope.launch { watch.follow() }
            runCurrent()
            assertEquals(1, asks)
            advanceTimeBy(WEATHER_AGAIN_MS + 1)
            assertEquals(2, asks)
        }

    private fun wetAt(fromM: Double) = Floods(listOf(FloodStretch(fromM, fromM + 300.0)), 300.0, emptyList(), emptyList(), emptyList())

    private fun heavy(
        fromM: Double,
        toM: Double,
    ) = WeatherAhead(WeatherKind.HEAVY_RAIN, fromM = fromM, certainM = fromM, toM = toM, atUnix = 0L)

    private fun warning(floods: Boolean) =
        OfficialWarning(WarningSource.INMET, WarningLevel.SEVERE, "Chuvas Intensas", floods, 0.0, LENGTH_M, 0L)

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
}
