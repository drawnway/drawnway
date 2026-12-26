package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.CorrectedRoute
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RoadTile
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteCorrection
import app.drawnway.core.RouteCorrectionAnswer
import app.drawnway.core.RouteCorrections
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteProblem
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class RouteCheckerTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val line = listOf(Point(0.0, 0.0), Point(0.0, 0.1))
    private val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = line, id = "a")
    private val state = MutableStateFlow(UiState(route = route, phase = Phase.Ready))
    private val problem = RouteProblem(ProblemKind.NO_ROAD, 100.0, 200.0, Point(0.0, 0.05), null, line)

    private var online = true
    private var broken = false
    private var matched = 0
    private var ways = 0
    private var replaced = 1u
    private var roadProblems = listOf(problem)

    /** The stretches handed to the core, to plan and to join. */
    private val recalculated = mutableListOf<List<RouteProblem>>()
    private val answersKept = mutableMapOf<String, ByteArray>()
    private var limitsAsked = 0

    /** The outlines of the zones each way was asked to stay out of. */
    private val keptOff = mutableListOf<List<Point>>()
    private var aroundZone = RoadAnswer(byteArrayOf(1))
    private var zoneOnLine = true
    private val zone = PlateZone("z", "Centre", endMin = 600, approximate = true, outline = line + Point(0.1, 0.1))
    private val roads = MutableStateFlow<KnownRoads?>(null)
    private var answer = CompletableDeferred(RoadAnswer(byteArrayOf(1)))
    private val opened = mutableListOf<RouteSource.Saved>()

    /** The list each corrected version on disk was made for. */
    private val marks = mutableMapOf<String, String>()

    /** The version the driver left each route on, by what was written of it. */
    private val chosen = mutableMapOf<String, Boolean>()

    /** Runs once, while an answer is being read. */
    private var whileReading: (() -> Unit)? = null
    private val readWith = mutableListOf<List<RefusedEntry>>()

    /** The files of closed roads on the device, and those that can be brought. Null when there are none. */
    private var keptHours: ClosedFiles? = null
    private var publishedHours: ClosedFiles? = null
    private val minutes = MutableStateFlow(0)

    private val core =
        object : CheckCore {
            override suspend fun requests(file: DrivenFile): List<String> = listOf("match")

            override suspend fun read(
                file: DrivenFile,
                answer: ByteArray,
                refused: List<RefusedEntry>,
            ): RouteCheck {
                if (broken) throw CoreException.NoRoute()
                readWith += refused
                whileReading?.also { whileReading = null }?.invoke()
                return RouteCheck(listOf(problem), 900.0, 900.0, true)
            }

            /** Every refused place is on the line, and the roads tell of [problem]. */
            override suspend fun readKept(
                file: DrivenFile,
                roads: ByteArray?,
                refused: List<RefusedEntry>,
            ): RouteCheck {
                val known = roads != null
                val found =
                    refused.filter { zoneOnLine || !it.id.isZone() }.map { problem.copy(kind = ProblemKind.REFUSED_SPOT, refused = it.id) }
                return RouteCheck(
                    problems = found + roadProblems.takeIf { known }.orEmpty(),
                    checkedM = if (known) 900.0 else 0.0,
                    totalM = 900.0,
                    oneWaysChecked = known,
                    roadsChecked = known,
                )
            }

            override suspend fun hoursTiles(file: DrivenFile): List<RoadTile> = listOf(RoadTile(1u, 2u))

            /** The road of [problem] is closed at this hour when the files say anything. */
            override suspend fun withHours(
                file: DrivenFile,
                check: RouteCheck,
                files: List<ByteArray>,
                options: RouteOptions,
                at: LocalMoment,
            ): RouteCheck {
                val open = check.problems.filterNot { it.kind == ProblemKind.CLOSED_NOW }
                val closed = files.map { problem.copy(kind = ProblemKind.CLOSED_NOW) }
                return check.copy(problems = open + closed, hoursChecked = true, changesWithTheHour = files.isNotEmpty())
            }

            override suspend fun corrections(
                file: DrivenFile,
                problems: List<RouteProblem>,
                options: RouteOptions,
                refused: List<RefusedEntry>,
            ): RouteCorrections {
                recalculated += problems
                return RouteCorrections(problems.map { RouteCorrection(it.fromM, it.toM, "way", partialRequest = null) }, tooMany = false)
            }

            override suspend fun corrected(
                file: DrivenFile,
                problems: List<RouteProblem>,
                answers: List<RouteCorrectionAnswer>,
                refused: List<RefusedEntry>,
                name: String,
            ): CorrectedRoute {
                recalculated += problems
                return CorrectedRoute(name.encodeToByteArray(), replaced, noWayAround = emptyList(), notAsked = emptyList())
            }
        }

    private val checker =
        RouteChecker(
            state,
            scope,
            dispatcher,
            core,
            CheckServices(
                online = { online },
                file = { byteArrayOf(0) },
                match = {
                    matched++
                    answer.await()
                },
                way = {
                    ways++
                    answer.await()
                },
                wayOff = { _, zones ->
                    keptOff += zones
                    aroundZone
                },
                roads = roads,
                fixed = { _, _ -> byteArrayOf(2) },
                keepFixed = { id, reversed, _, mark ->
                    marks["$id/$reversed"] = mark
                    true
                },
                fixedMark = { id, reversed -> marks["$id/$reversed"] },
                answers = { id, reversed -> answersKept["$id/$reversed"] },
                keepAnswers = { id, reversed, bytes ->
                    answersKept["$id/$reversed"] = bytes
                    true
                },
                choose = { id, reversed, corrected -> chosen["$id/$reversed"] = corrected },
                closedRoads = { _, ask -> if (ask) publishedHours else keptHours },
                minutes = minutes,
            ),
            open = { opened += it },
        )

    private val shown get() = state.value.routeCheck.of(state.value.route)

    private fun checking(steps: suspend TestScope.() -> Unit) = scope.runTest { steps() }

    private fun TestScope.check() {
        checker.check()
        runCurrent()
    }

    @Test
    fun oneRequestIsUnderWayAtATimeAndItsResultIsKept() =
        checking {
            answer = CompletableDeferred()

            check()
            check()

            assertEquals(1, matched)
            assertEquals(true, shown.busy)

            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertFalse(shown.busy)
            assertEquals(listOf(problem), shown.problems)
        }

    @Test
    fun aRoadClosedAtThisHourIsFoundAndGoneAroundWithNoNetwork() =
        checking {
            val following = checker.follow()
            online = false
            keptHours = ClosedFiles(listOf(byteArrayOf(1)), fresh = true)
            runCurrent()

            assertEquals(listOf(ProblemKind.CLOSED_NOW), state.value.question().map { it.kind })
            assertEquals(0, matched)

            // The region on the device answers in place of the network.
            online = true
            checker.recalculate(emptyList())
            runCurrent()
            assertEquals(1, ways)
            following.cancel()
        }

    @Test
    fun aFileOfClosedRoadsThatIsOldIsUsedUntilTheNewOneArrives() =
        checking {
            val following = checker.follow()
            keptHours = ClosedFiles(listOf(byteArrayOf(1)), fresh = false)
            publishedHours = ClosedFiles(emptyList(), fresh = true)
            runCurrent()

            assertEquals(emptyList<ProblemKind>(), state.value.question().map { it.kind })
            assertEquals(true, shown.check?.hoursChecked)
            following.cancel()
        }

    @Test
    fun aRoadThatOpensWhileTheRouteIsLookedAtIsNoLongerClosed() =
        checking {
            val following = checker.follow()
            keptHours = ClosedFiles(listOf(byteArrayOf(1)), fresh = true)
            runCurrent()
            assertEquals(listOf(ProblemKind.CLOSED_NOW), state.value.question().map { it.kind })

            keptHours = ClosedFiles(emptyList(), fresh = true)
            runCurrent()
            assertEquals(listOf(ProblemKind.CLOSED_NOW), state.value.question().map { it.kind })
            minutes.value = 1
            runCurrent()
            assertEquals(emptyList<ProblemKind>(), state.value.question().map { it.kind })
            following.cancel()
        }

    @Test
    fun aRoadThatOpensIsNoLongerMarkedOnACorrectedLine() =
        checking {
            val stays = problem.copy(kind = ProblemKind.NARROW_ROAD)
            val left = listOf(stays, problem.copy(kind = ProblemKind.CLOSED_NOW))
            val made = RouteVersions("a", false, emptyList(), VersionStatus.Ready, asked = listOf(problem), left = left)
            state.update { it.copy(route = route.copy(corrected = true), versions = made) }
            val following = checker.follow()
            keptHours = ClosedFiles(listOf(byteArrayOf(1)), fresh = true)
            runCurrent()
            minutes.value = 1
            runCurrent()
            assertEquals(left, state.value.problemsOnMap())

            keptHours = ClosedFiles(emptyList(), fresh = true)
            minutes.value = 2
            runCurrent()
            assertEquals(listOf(stays), state.value.problemsOnMap())
            following.cancel()
        }

    @Test
    fun hoursThatAreNotKnownAreNotSaidToBeChecked() =
        checking {
            val following = checker.follow()
            runCurrent()
            assertEquals(false, shown.check?.hoursChecked)
            following.cancel()
        }

    @Test
    fun offlineNothingIsAskedAndItIsSaid() =
        checking {
            online = false

            check()

            assertEquals(0, matched)
            assertEquals(CheckFailure.Offline, shown.failure)
            assertFalse(shown.busy)
        }

    @Test
    fun aServiceThatDoesNotAnswerIsSaidAndCanBeAskedAgain() =
        checking {
            answer = CompletableDeferred(RoadAnswer(problem = RoadProblem.Unreachable))
            check()
            assertEquals(CheckFailure.Unreachable, shown.failure)

            answer = CompletableDeferred(RoadAnswer(byteArrayOf(1)))
            check()

            assertNull(shown.failure)
            assertEquals(2, matched)
        }

    @Test
    fun anAnswerTheCoreCannotReadIsSaid() =
        checking {
            broken = true

            check()

            assertEquals(CheckFailure.NotChecked, shown.failure)
            assertFalse(shown.busy)
        }

    @Test
    fun whatWasFoundOnOneRouteIsNotShownOnAnother() =
        checking {
            answer = CompletableDeferred()
            check()

            state.update { it.copy(route = route.copy(id = "b")) }
            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertTrue(shown.problems.isEmpty())
            assertNull(shown.check)
        }

    private val second = problem.copy(fromM = 500.0, toM = 600.0)

    /** The route as open, with roads known that show [problem]. Nothing is answered yet. */
    private fun TestScope.opening(preferences: Preferences = Preferences()): Job {
        state.update { it.copy(preferences = preferences) }
        roads.value = KnownRoads(route.load, byteArrayOf(1))
        val following = checker.follow()
        runCurrent()
        return following
    }

    /** The same, and the driver says yes to all of it. */
    private fun TestScope.accepting(): Job {
        val following = opening()
        checker.recalculate(state.value.question())
        runCurrent()
        return following
    }

    @Test
    fun nothingIsAskedOfTheServiceBeforeTheDriverSaysYes() =
        checking {
            val following = opening(Preferences(onlineLookups = true))
            advanceTimeBy(BETWEEN_CORRECTIONS_MS * 5)
            runCurrent()

            assertEquals(listOf(problem), state.value.question())
            assertEquals(0, ways + matched)
            assertTrue(opened.isEmpty())
            assertNull(state.value.versions)
            following.cancel()
        }

    @Test
    fun afterYesTheCorrectedVersionIsChosen() =
        checking {
            val following = accepting()

            val versions = checkNotNull(state.value.versions)
            assertEquals(VersionStatus.Ready, versions.status)
            assertEquals(listOf(problem), versions.avoided)
            assertEquals(listOf(true), opened.map { it.corrected })
            assertEquals(1, ways)
            assertTrue(state.value.question().isEmpty())
            following.cancel()
        }

    @Test
    fun aRouteThatWasBroughtGoesAroundAZoneOnceAskedToAndForThisTripOnly() =
        checking {
            roadProblems = emptyList()
            val following = opening()
            assertTrue(state.value.question().isEmpty())

            checker.aroundZone(zone)
            runCurrent()

            assertEquals(listOf(zone.outline), keptOff)
            assertEquals(0, ways)
            assertEquals(VersionStatus.Ready, state.value.versions?.status)
            assertEquals(listOf(true), opened.map { it.corrected })

            state.update { it.copy(phase = Phase.Idle, route = null) }
            runCurrent()
            assertTrue(state.value.zonesOff.isEmpty())
            following.cancel()
        }

    @Test
    fun aZoneThatOnlyTheCorrectedLineEntersIsGoneAroundToo() =
        checking {
            zoneOnLine = false
            val following = accepting()
            state.update { it.copy(route = it.route?.copy(corrected = true)) }
            runCurrent()

            checker.aroundZone(zone)
            runCurrent()

            assertEquals(listOf(zone.outline), keptOff)
            assertEquals(listOf(problem), state.value.versions?.asked)
            following.cancel()
        }

    @Test
    fun aStartInsideTheZoneIsSaidAndTheLineStaysAsDrawn() =
        checking {
            aroundZone = RoadAnswer(problem = RoadProblem.InsideZone)
            val following = opening()

            checker.aroundZone(zone)
            runCurrent()

            assertEquals(CheckFailure.InsideZone, state.value.versions?.failure)
            assertTrue(opened.isEmpty())
            following.cancel()
        }

    @Test
    fun onlyTheAcceptedStretchesAreRecalculated() =
        checking {
            roadProblems = listOf(problem, second)
            val following = opening()

            checker.recalculate(listOf(second))
            runCurrent()

            assertEquals(listOf(listOf(second), listOf(second)), recalculated)
            assertEquals(1, ways)
            assertEquals(listOf(problem), state.value.versions?.declined)
            following.cancel()
        }

    @Test
    fun aKeptRouteIsNotAskedAboutAgainUntilTheListChanges() =
        checking {
            val following = opening()

            checker.keep()
            runCurrent()
            assertTrue(state.value.question().isEmpty())
            // Opened again, with nothing but what is on disk.
            state.update { it.copy(route = route.copy(load = 3uL), routeCheck = RouteCheckState()) }
            roads.value = KnownRoads(3uL, byteArrayOf(1))
            runCurrent()
            assertTrue(state.value.question().isEmpty())
            assertEquals(listOf(problem), shown.problems)

            state.update { it.copy(refused = listOf(bridge)) }
            runCurrent()

            assertEquals(2, state.value.question().size)
            assertEquals(0, ways)
            following.cancel()
        }

    @Test
    fun startingWithNoAnswerDrivesTheFile() =
        checking {
            val following = opening()

            state.update { it.copy(phase = Phase.Driving) }
            runCurrent()
            checker.recalculate(listOf(problem))
            runCurrent()

            assertTrue(state.value.question().isEmpty())
            assertEquals(route, state.value.route)
            assertTrue(opened.isEmpty())
            assertEquals(0, ways)
            following.cancel()
        }

    @Test
    fun asDrawnOpensTheRoutesOwnFile() =
        checking {
            val following = accepting()
            state.update { it.copy(route = route.copy(corrected = true)) }
            runCurrent()

            checker.show(corrected = false)

            assertEquals(false, opened.last().corrected)
            assertEquals("a", opened.last().id)
            runCurrent()
            assertEquals(mapOf("a/false" to false), chosen)
            following.cancel()
        }

    @Test
    fun withTheSwitchOffTheProblemIsOnlyShown() =
        checking {
            val following = opening(Preferences(askToRecalculate = false))

            checker.recalculate(listOf(problem))
            runCurrent()

            assertTrue(state.value.question().isEmpty())
            assertEquals(listOf(problem), shown.problems)
            assertEquals(0, ways)
            following.cancel()
        }

    @Test
    fun aCorrectionThatComesAfterTheDriverSetOffIsDropped() =
        checking {
            answer = CompletableDeferred()
            val following = accepting()

            state.update { it.copy(phase = Phase.Driving) }
            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertTrue(opened.isEmpty())
            assertNull(state.value.versions)
            following.cancel()
        }

    @Test
    fun aCorrectionForAnotherRouteIsDropped() =
        checking {
            answer = CompletableDeferred()
            val following = accepting()

            state.update { it.copy(route = route.copy(id = "b")) }
            answer.complete(RoadAnswer(byteArrayOf(1)))
            runCurrent()

            assertTrue(opened.isEmpty())
            assertNull(state.value.versions)
            following.cancel()
        }

    @Test
    fun aStretchWithNoWayAroundOpensNoRouteAndIsSaid() =
        checking {
            replaced = 0u
            answer = CompletableDeferred(RoadAnswer(problem = RoadProblem.NoWay))

            val following = accepting()

            assertEquals(VersionStatus.NoneFound, state.value.versions?.status)
            assertTrue(opened.isEmpty())
            following.cancel()
        }

    @Test
    fun anErrorOfTheServiceIsNotSaidAsNoWayAround() =
        checking {
            answer = CompletableDeferred(RoadAnswer(problem = RoadProblem.Nothing))

            val following = accepting()

            assertEquals(CheckFailure.ServerError, state.value.versions?.failure)
            assertTrue(opened.isEmpty())
            following.cancel()
        }

    private val fixedRoute = route.copy(corrected = true)

    @Test
    fun afterARestartTheKeptCorrectedVersionIsOfferedAgain() =
        checking {
            marks["a/false"] = listMark(emptyList(), line)

            val following = opening()

            val versions = checkNotNull(state.value.versions)
            assertEquals(VersionStatus.Ready, versions.status)
            assertTrue(versions.recalled)
            assertTrue(state.value.question().isEmpty())
            checker.show(corrected = true)
            assertEquals(listOf(true), opened.map { it.corrected })
            following.cancel()
        }

    @Test
    fun onACorrectedLineOnlyWhatIsStillOnItIsMarked() {
        val gone = RouteProblem(ProblemKind.REFUSED_STREET, 1.0, 2.0, Point(48.8606, 2.3376), "Rivoli", emptyList(), 1u)
        val stays = gone.copy(road = "Tuileries", refused = 2u)
        val versions =
            RouteVersions(
                checkNotNull(fixedRoute.id),
                fixedRoute.reversed,
                refused = emptyList(),
                status = VersionStatus.Ready,
                asked = listOf(gone),
                declined = listOf(stays),
                left = listOf(stays),
            )

        assertEquals(listOf(stays), UiState(route = fixedRoute, versions = versions).problemsOnMap())
    }

    @Test
    fun aCorrectedRouteNothingIsKnownOfStillLeadsBackToTheLineAsDrawn() =
        checking {
            state.update { it.copy(route = fixedRoute) }
            val following = opening()

            checker.show(corrected = false)

            assertEquals(listOf(false), opened.map { it.corrected })
            following.cancel()
        }

    @Test
    fun afterARestartACorrectedLineMadeForAnotherListIsPutBack() =
        checking {
            marks["a/false"] = listMark(listOf(bridge), line)
            state.update { it.copy(route = fixedRoute) }

            val following = opening()

            assertEquals(listOf(false), opened.map { it.corrected })
            assertNull(state.value.versions)
            following.cancel()
        }

    @Test
    fun aListChangedDuringATripPutsTheCorrectedLineBackOnceItEnds() =
        checking {
            marks["a/false"] = listMark(emptyList(), line)
            state.update { it.copy(route = fixedRoute) }
            val following = opening()
            state.update { it.copy(phase = Phase.Driving) }
            runCurrent()

            state.update { it.copy(refused = listOf(bridge)) }
            runCurrent()
            assertEquals(emptyList<RouteSource.Saved>(), opened)

            state.update { it.copy(phase = Phase.Ready) }
            runCurrent()
            assertEquals(listOf(false), opened.map { it.corrected })
            following.cancel()
        }

    @Test
    fun anotherNameForAPlaceKeepsTheCorrectedLine() =
        checking {
            marks["a/false"] = listMark(listOf(bridge), line)
            state.update { it.copy(route = fixedRoute, refused = listOf(bridge)) }
            val following = opening()

            state.update { it.copy(refused = listOf(bridge.copy(name = "The old bridge"))) }
            runCurrent()

            assertEquals(emptyList<RouteSource.Saved>(), opened)
            assertEquals(VersionStatus.Ready, state.value.versionsShown()?.status)
            following.cancel()
        }

    @Test
    fun aTripBeingTakenUpAgainKeepsTheCorrectedLineItWasDriving() =
        checking {
            marks["a/false"] = listMark(listOf(bridge), line)
            val marker = TripMarker("a", reversed = false, startedAtMillis = 0, corrected = true)
            state.update { it.copy(route = fixedRoute, resumable = marker) }

            val following = opening()

            assertTrue(opened.isEmpty())
            following.cancel()
        }

    @Test
    fun anAnswerReadForAListThatChangedMeanwhileIsReadAgain() =
        checking {
            whileReading = { state.update { it.copy(refused = listOf(bridge)) } }

            check()

            assertEquals(listOf(emptyList(), listOf(bridge)), readWith)
        }

    @Test
    fun aRouteFromTheRouterIsNotChecked() =
        checking {
            state.update { it.copy(route = route.copy(calculated = true)) }

            check()

            assertEquals(0, matched)
        }

    private val bridge = RefusedEntry(4u, "Bridge", enabled = true, place = RefusedPlace.Spot(Point(0.0, 0.05)))

    /** The route as the core numbers it, and what looks up its roads when it opens. */
    private val loaded = route.copy(load = 7uL)

    private fun keeper() =
        RoadLimitsKeeper(
            state,
            scope,
            dispatcher,
            online = { online },
            ask = {
                limitsAsked++
                byteArrayOf(1)
            },
            core = RoadLimitsCore(requests = { listOf("limits") }, take = { _, answer -> answer }, restore = { _, _ -> false }),
            folder = disk.root,
        )

    @Test
    fun withoutConsentARouteThatOpensSendsNoRequestAndItsRoadsAreNotChecked() =
        checking {
            val following = checker.follow()
            state.update { it.copy(route = loaded, refused = listOf(bridge), preferences = Preferences(onlineLookups = false)) }

            keeper().refresh()
            runCurrent()

            assertEquals(0, matched + ways + limitsAsked)
            // The spots and areas need no network, so they are held against the line all the same.
            assertEquals(listOf(4u), shown.problems.map { it.refused })
            assertFalse(checkNotNull(shown.check).roadsChecked)
            following.cancel()
        }

    @Test
    fun withConsentTheOneRequestForTheLimitsAlsoChecksTheRoute() =
        checking {
            val following = checker.follow()
            val chosen = Preferences(onlineLookups = true, roadLimits = false, roughAlerts = false)
            state.update { it.copy(route = loaded, preferences = chosen) }
            val keeper = keeper()

            keeper.refresh()
            runCurrent()
            roads.value = keeper.roads.value
            runCurrent()

            assertEquals(1, limitsAsked)
            assertEquals(0, matched)
            assertTrue(checkNotNull(shown.check).roadsChecked)
            assertEquals(listOf(problem), shown.problems)
            following.cancel()
        }

    @Test
    fun aPlaceRefusedLaterIsLookedForOnTheOpenRouteWithNoRequest() =
        checking {
            val following = checker.follow()
            state.update { it.copy(route = loaded) }
            roads.value = KnownRoads(7uL, byteArrayOf(1))
            runCurrent()

            state.update { it.copy(refused = listOf(bridge)) }
            runCurrent()

            assertEquals(2, shown.problems.size)
            assertEquals(0, matched)
            following.cancel()
        }

    @Test
    fun theRoadsOfAnotherRouteSayNothingOfThisOne() =
        checking {
            val following = checker.follow()
            roads.value = KnownRoads(6uL, byteArrayOf(1))
            state.update { it.copy(route = loaded) }
            runCurrent()

            assertFalse(checkNotNull(shown.check).roadsChecked)
            following.cancel()
        }
}
