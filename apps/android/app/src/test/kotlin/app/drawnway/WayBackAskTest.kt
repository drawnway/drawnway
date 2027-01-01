package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.DriveState
import app.drawnway.core.KeptOff
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RoadChoice
import app.drawnway.core.RouteProblem
import app.drawnway.core.StreetStretch
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class WayBackAskTest {
    private var wanted = true
    private var path = emptyList<Point>()

    private fun shownAfter(answer: () -> RoadAnswer): WayBackShown {
        var shown = WayBackShown()
        runTest {
            val core = WayBackCore(request = { WayBackRequest("{}").takeIf { wanted } }, take = { path })
            val wayBack = WayBack(this, StandardTestDispatcher(testScheduler), core) { answer() }
            wayBack.ask()
            testScheduler.advanceUntilIdle()
            shown = wayBack.shown.value
        }
        return shown
    }

    @Test
    fun `a street that cannot be kept off is still asked for by its name`() {
        val here = Point(1.0, 1.0)
        val off = KeptOff(listOf(here), listOf(AvoidedStreet("High Street", listOf(here), listOf(here)))).byNameOnly()

        assertEquals(KeptOff(emptyList(), listOf(AvoidedStreet("High Street", emptyList(), emptyList()))), off)
    }

    @Test
    fun `a whole street on the way back is told by the names of its roads`() {
        val (here, there) = Point(1.0, 1.0) to Point(1.0, 1.01)
        val place = RefusedPlace.Street(points = listOf(here), stretch = null, oneWay = false)
        val street = RefusedEntry(1u, "High Street", true, place)
        val asked = UiState(refused = listOf(street)).wayBackChoices()
        val way = RoadChoice(ByteArray(0), listOf(here, there), 60.0, 100.0, false, false, listOf(StreetStretch("High Street", here)))
        // By the line alone no street is found.
        val list = OffRefused({ listOf(street) }, find = { _, _ -> emptyList() })
        val met = { streets: List<StreetStretch> ->
            list.enteredBy(byteArrayOf(), asked, WayBackRead({ emptyList() }, { _, _ -> way.copy(stillAlong = streets) }))
        }

        assertEquals(listOf(Entered(ProblemKind.REFUSED_STREET, "High Street", 1u)), met(way.stillAlong))
        assertEquals(emptyList<Entered>(), met(emptyList()))
    }

    @Test
    fun `a part of a street on the way back is told and its road asked for by name`() {
        val (here, there) = Point(1.0, 1.0) to Point(1.0, 1.01)
        val part = RefusedPlace.Street(points = listOf(here), stretch = listOf(here, there), oneWay = false)
        val entry = RefusedEntry(1u, "High Street", true, part)
        val met = RouteProblem(ProblemKind.REFUSED_STREET, 0.0, 100.0, here, "High Street", listOf(here, there), 1u)
        val way = RoadChoice(ByteArray(0), listOf(here, there), 60.0, 100.0, false, false, emptyList(), refusedParts = listOf(met))
        val parts = mutableListOf<List<RefusedEntry>>()
        val told = { list: RefusedEntry ->
            val asked = UiState(refused = listOf(list)).wayBackChoices()
            val off = OffRefused({ listOf(list) }, find = { _, _ -> emptyList() })
            asked.off.streets to
                off.enteredBy(
                    byteArrayOf(),
                    asked,
                    WayBackRead({ emptyList() }, { _, with -> way.also { parts += with.refused.partsOfStreets() } }),
                )
        }

        val byName = AvoidedStreet("High Street", emptyList(), emptyList())
        assertEquals(listOf(byName) to listOf(Entered(ProblemKind.REFUSED_STREET, "High Street", 1u)), told(entry))
        // A road with no name cannot be asked for, and is known by where it lies.
        val unnamed = entry.copy(name = null)
        assertEquals(1u, told(unnamed).second.single().refused)
        assertEquals(emptyList<AvoidedStreet>(), told(unnamed).first)
        assertEquals(listOf(listOf(entry), listOf(unnamed), listOf(unnamed)), parts)
        // Its hours ended since the way was calculated.
        val open = OffRefused({ emptyList() }, find = { _, _ -> emptyList() })
        assertEquals(emptyList<Entered>(), open.entered(way))
        assertEquals(emptyList<RouteProblem>(), open.stretches(way))
    }

    @Test
    fun aFailureIsToldOnlyWhileTheDriverStillWaitsForAPath() {
        val offline = RoadAnswer(problem = RoadProblem.Unreachable)
        assertEquals(WayBackShown(problem = WayBackProblem.NoConnection), shownAfter { offline })
        val late =
            shownAfter {
                wanted = false
                offline
            }
        assertEquals(WayBackShown(), late)
    }

    @Test
    fun anAnswerTheCoreCannotUseIsNoWay() {
        assertEquals(WayBackShown(problem = WayBackProblem.NoWay), shownAfter { RoadAnswer(bytes = byteArrayOf()) })
        path = listOf(Point(1.0, 1.0), Point(1.0, 2.0))
        assertEquals(WayBackShown(path = path), shownAfter { RoadAnswer(bytes = byteArrayOf()) })
    }

    @Test
    fun aWayAskedForAnewTakesThePlaceOfTheOneStillAskedFor() =
        runTest {
            val answers = mapOf("old" to CompletableDeferred<RoadAnswer>(), "new" to CompletableDeferred())
            var to = "old"
            val told = mutableListOf<String>()
            val core =
                WayBackCore(
                    request = { WayBackRequest(to) },
                    take = { bytes -> listOf(Point(1.0, 1.0)).also { told += "take ${bytes.decodeToString()}" } },
                    asked = { told += "asked" },
                    failed = { told += "failed" },
                )
            val wayBack = WayBack(this, StandardTestDispatcher(testScheduler), core) { answers.getValue(it).await() }
            wayBack.ask()
            testScheduler.runCurrent()
            to = "new"
            wayBack.askAnew()
            testScheduler.runCurrent()
            answers.getValue("old").complete(RoadAnswer(bytes = "old".encodeToByteArray()))
            testScheduler.runCurrent()
            assertEquals(WayBackShown(asking = true), wayBack.shown.value)
            answers.getValue("new").complete(RoadAnswer(bytes = "new".encodeToByteArray()))
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("asked", "failed", "asked", "take new"), told)
            assertEquals(listOf(Point(1.0, 1.0)), wayBack.shown.value.path)
        }

    /** The engine on the phone goes on with what nobody calls off, and what a way enters is told before it is taken. */
    @Test
    fun aWayDroppedWhileItIsAskedForOnceMoreLeavesNothingBehind() =
        runTest {
            val area = Entered(ProblemKind.REFUSED_AREA, "Area 1", 1u)
            val second = CompletableDeferred<RoadAnswer>()
            val taking = CompletableDeferred<Unit>()
            var loops = true
            var calledOff = false
            val core =
                WayBackCore(
                    request = { past -> WayBackRequest("past $past") },
                    take = {
                        taking.await()
                        emptyList()
                    },
                    loops = { 600.0.takeIf { loops } },
                    entered = { listOf(area) },
                )
            val wayBack =
                WayBack(this, StandardTestDispatcher(testScheduler), core) { body ->
                    try {
                        if (body == "past null") RoadAnswer(bytes = byteArrayOf()) else second.await()
                    } catch (stop: CancellationException) {
                        calledOff = true
                        throw stop
                    }
                }
            wayBack.ask()
            testScheduler.runCurrent()
            wayBack.drop()
            testScheduler.runCurrent()
            assertEquals(true, calledOff)

            loops = false
            wayBack.ask()
            testScheduler.runCurrent()
            assertEquals(WayBackShown(asking = true, entered = listOf(area)), wayBack.shown.value)
            wayBack.drop()
            testScheduler.runCurrent()
            assertEquals(WayBackShown(), wayBack.shown.value)
        }

    @Test
    fun aServiceErrorIsNotSaidAsNoWay() {
        val error = shownAfter { RoadAnswer(problem = RoadProblem.Nothing) }
        assertEquals(WayBackShown(problem = WayBackProblem.ServiceError), error)
        val none = shownAfter { RoadAnswer(problem = RoadProblem.NoWay) }
        assertEquals(WayBackShown(problem = WayBackProblem.NoWay), none)
    }

    /** What is asked, and which answer is taken, when the first goes round the block. */
    private fun roundTheBlock(
        spares: Boolean = true,
        entered: List<Entered> = emptyList(),
        enteredFirst: List<Entered> = emptyList(),
        secondTakesMs: Long = 0,
        usable: Boolean = true,
        shown: (WayBackShown) -> Unit = {},
    ): Pair<List<String>, List<String>> {
        val sent = mutableListOf<String>()
        val taken = mutableListOf<String>()
        val second = "past 600.0"
        runTest {
            val core =
                WayBackCore(
                    request = { past -> WayBackRequest("past $past") },
                    take = { bytes -> listOf(Point(1.0, 1.0)).also { taken += bytes.decodeToString() } },
                    takeEither = { first, past ->
                        taken += (if (usable) past else first).decodeToString()
                        WayBackTaken(listOf(Point(1.0, 1.0)), past = usable)
                    },
                    loops = { bytes -> 600.0.takeIf { bytes.decodeToString() == "past null" } },
                    spares = { _, _ -> spares },
                    entered = { bytes -> if (bytes.decodeToString() == second) entered else enteredFirst },
                )
            val wayBack =
                WayBack(this, StandardTestDispatcher(testScheduler), core) { body ->
                    sent += body
                    if (body == second) delay(secondTakesMs)
                    RoadAnswer(bytes = body.encodeToByteArray())
                }
            wayBack.ask()
            testScheduler.advanceUntilIdle()
            shown(wayBack.shown.value)
        }
        return sent to taken
    }

    @Test
    fun aWayBackRoundTheBlockIsAskedForOnceMoreAndTheOneWithNoLoopIsTaken() {
        val both = listOf("past null", "past 600.0")
        assertEquals(both to listOf("past 600.0"), roundTheBlock())
        assertEquals(both to listOf("past null"), roundTheBlock(spares = false))
    }

    @Test
    fun theFirstWayBackIsKeptWhenTheOtherEntersWhatIsRefusedOrComesTooLate() {
        val both = listOf("past null", "past 600.0")
        val area = Entered(ProblemKind.REFUSED_AREA, "Area 1", 1u)
        assertEquals(both to listOf("past null"), roundTheBlock(entered = listOf(area)))
        val another = Entered(ProblemKind.REFUSED_AREA, "Area 2", 2u)
        assertEquals(both to listOf("past null"), roundTheBlock(entered = listOf(area), enteredFirst = listOf(another)))
        assertEquals(both to listOf("past 600.0"), roundTheBlock(entered = listOf(area), enteredFirst = listOf(area, another)))
        assertEquals(both to listOf("past null"), roundTheBlock(secondTakesMs = 12_000))
    }

    @Test
    fun theFirstWayBackIsTakenWhenTheOtherNoLongerBeginsWhereTheDriverIs() {
        val area = Entered(ProblemKind.REFUSED_AREA, "Area 1", 1u)
        val told = mutableListOf<List<Entered>>()
        val both = listOf("past null", "past 600.0")
        for ((usable, taken) in listOf(false to "past null", true to "past 600.0")) {
            assertEquals(both to listOf(taken), roundTheBlock(usable = usable, enteredFirst = listOf(area)) { told += it.entered })
        }
        // What is named is what the one taken enters.
        assertEquals(listOf(listOf(area), emptyList()), told)
    }

    @Test
    fun whatIsRefusedGivesWayWhenItClosesEveryWayBack() =
        runTest {
            path = listOf(Point(1.0, 1.0), Point(1.0, 2.0))
            val area = Entered(ProblemKind.REFUSED_AREA, "Area 1", 1u)
            val core =
                WayBackCore(
                    request = { WayBackRequest("around", "through") },
                    take = { path },
                    entered = { listOf(area) },
                )
            val sent = mutableListOf<String>()
            val wayBack =
                WayBack(this, StandardTestDispatcher(testScheduler), core) { body ->
                    sent += body
                    if (body == "around") RoadAnswer(problem = RoadProblem.NoWay) else RoadAnswer(bytes = byteArrayOf())
                }
            wayBack.ask()
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("around", "through"), sent)
            assertEquals(WayBackShown(path = path, entered = listOf(area), through = true), wayBack.shown.value)
        }

    private val told = mutableListOf<String>()

    private fun TestScope.following(
        drive: MutableStateFlow<DriveState?>,
        reroute: suspend (Int) -> WayBackShown = { WayBackShown() },
        route: suspend (String) -> RoadAnswer,
    ): WayBack {
        val core =
            WayBackCore(
                request = { WayBackRequest("{}").takeIf { wanted } },
                take = { path },
                asked = { told += "asked" },
                failed = { told += "failed" },
            )
        return WayBack(backgroundScope, StandardTestDispatcher(testScheduler), core, drive, reroute, route).also { it.follow() }
    }

    @Test
    fun itAsksByItselfOnlyWhenTheCoreSaysSoAndOneAtATime() =
        runTest {
            val drive = MutableStateFlow<DriveState?>(away(due = false))
            val answer = CompletableDeferred<RoadAnswer>()
            val wayBack = following(drive) { answer.await() }
            testScheduler.runCurrent()
            assertEquals(emptyList<String>(), told)

            drive.value = away(due = true)
            testScheduler.runCurrent()
            drive.value = away(due = true, remainingM = 900.0)
            testScheduler.runCurrent()
            assertEquals(listOf("asked"), told)

            // An error goes to the core, and is not shown to a driver who asked for nothing.
            answer.complete(RoadAnswer(problem = RoadProblem.Unreachable))
            testScheduler.runCurrent()
            assertEquals(listOf("asked", "failed"), told)
            assertEquals(WayBackShown(), wayBack.shown.value)
        }

    @Test
    fun aTapWhileItAsksByItselfIsToldHowThatRequestEnds() =
        runTest {
            val drive = MutableStateFlow<DriveState?>(away(due = true))
            val answer = CompletableDeferred<RoadAnswer>()
            val wayBack = following(drive) { answer.await() }
            testScheduler.runCurrent()
            wayBack.ask()
            // The core says again that it is due, which takes nothing from the tap.
            drive.value = away(due = true, remainingM = 900.0)
            testScheduler.runCurrent()

            answer.complete(RoadAnswer(problem = RoadProblem.Unreachable))
            testScheduler.runCurrent()

            assertEquals(listOf("asked", "failed"), told)
            assertEquals(WayBackShown(problem = WayBackProblem.NoConnection), wayBack.shown.value)
        }

    @Test
    fun aCalculatedRouteIsAskedForAgainWithItsStopsAndNoPathIs() =
        runTest {
            val stops = mutableListOf<Int>()
            var paths = 0
            val reroute: suspend (Int) -> WayBackShown = { left ->
                stops += left
                WayBackShown()
            }
            following(MutableStateFlow(away(due = true, reroutes = true, stops = 2u)), reroute) {
                paths++
                RoadAnswer()
            }
            testScheduler.runCurrent()

            assertEquals(listOf(2), stops)
            assertEquals(0, paths)
            assertEquals(listOf("asked"), told)
        }

    @Test
    fun aRequestAnsweredWhenTheDriverIsBackOnTheLineIsStillReportedToTheCore() =
        runTest {
            val answer = CompletableDeferred<RoadAnswer>()
            val wayBack = following(MutableStateFlow(away(due = true))) { answer.await() }
            testScheduler.runCurrent()

            wanted = false
            answer.complete(RoadAnswer(problem = RoadProblem.Unreachable))
            testScheduler.runCurrent()

            assertEquals(listOf("asked", "failed"), told)
            assertEquals(WayBackShown(), wayBack.shown.value)
        }

    @Test
    fun theOldSwitchBecomesTheChoiceItWas() {
        assertEquals(WayBackChoice.Automatic, preferencesOf(mapOf("way_back" to "true")).wayBack)
        assertEquals(WayBackChoice.Never, preferencesOf(mapOf("way_back" to "false")).wayBack)
        val ask = Preferences(wayBack = WayBackChoice.Ask)
        assertEquals(WayBackChoice.Ask, preferencesOf(ask.toValues()).wayBack)
        assertEquals(WayBackChoice.Ask, preferencesOf(emptyMap(), kept = ask).wayBack)
    }

    private fun away(
        due: Boolean,
        reroutes: Boolean = false,
        stops: UInt = 0u,
        remainingM: Double = 1_000.0,
    ) = DriveState(
        position = Point(0.0, 0.0),
        bearingDeg = 0.0,
        speedKph = 40.0,
        remainingM = remainingM,
        timeLeftS = null,
        next = null,
        turnTowardDeg = 90.0,
        speeding = false,
        camera = null,
        zone = null,
        ahead = null,
        offRoute = true,
        offRouteByM = 80.0,
        confident = true,
        wayBackDue = due,
        reroutes = reroutes,
        stopsLeft = stops,
    )

    @Test
    fun `only the first way is asked again to keep off a spot as the second has little time`() {
        val sent = mutableListOf<String>()
        runTest {
            val core =
                WayBackCore(
                    request = { past -> WayBackRequest("past $past") },
                    take = { listOf(Point(1.0, 1.0)) },
                    loops = { 600.0 },
                    around = { request, ask ->
                        ask(request)
                        ask("$request, other carriageway")
                    },
                )
            val wayBack =
                WayBack(this, StandardTestDispatcher(testScheduler), core) { body ->
                    sent += body
                    RoadAnswer(bytes = body.encodeToByteArray())
                }
            wayBack.ask()
            testScheduler.advanceUntilIdle()
        }

        assertEquals(listOf("past null", "past null, other carriageway", "past 600.0"), sent)
    }
}
