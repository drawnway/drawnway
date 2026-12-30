package app.drawnway.car

import app.drawnway.BlockedWay
import app.drawnway.LoadedRoute
import app.drawnway.Phase
import app.drawnway.Preferences
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.RoadPlan
import app.drawnway.RouteCheckState
import app.drawnway.UiState
import app.drawnway.core.DistanceUnit
import app.drawnway.core.DriveState
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.NextTurn
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RoadChoice
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteProblem
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val MINUTE_MS = 60_000L

class CarViewTest {
    private val masp = Point(-23.5614, -46.6559)
    private val line = listOf(masp, Point(-23.5614, -46.6459))
    private val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 1, line = line, id = "a")
    private val driving = UiState(phase = Phase.Driving, route = route)

    private fun tens(
        meters: Double,
        preferences: Preferences,
    ) = ShownDistance(Math.round(meters / 10) * 10.0, 0u, DistanceUnit.METERS)

    private fun fix(
        distance: Double = 40.0,
        timeLeft: Double? = 90.0,
    ) = DriveState(
        position = masp,
        bearingDeg = 0.0,
        speedKph = 40.0,
        remainingM = 900.0,
        timeLeftS = timeLeft,
        next = NextTurn(Sign.LEFT, null, "Avenida", distance, then = Sign.RIGHT, tricky = null),
        turnTowardDeg = null,
        speeding = false,
        camera = null,
        zone = null,
        ahead = null,
        offRoute = false,
        offRouteByM = null,
        confident = true,
    )

    private fun view(
        state: UiState,
        fix: DriveState? = null,
        setUp: Boolean = true,
    ) = carView(state, fix, setUp, ::tens, MINUTE_MS)

    @Test
    fun nothingIsOfferedBeforeTheFirstRunIsAnswered() {
        assertEquals(CarView.Setup, view(UiState(), setUp = false))
    }

    @Test
    fun withNothingOpenTheCarOffersToChooseAndSaysWhatFailed() {
        assertEquals(CarView.Home(null), view(UiState()))
        assertEquals(CarView.Home(Problem.NoLocation), view(UiState(problem = Problem.NoLocation)))
    }

    @Test
    fun waitingForARouteIsSaid() {
        assertEquals(CarView.Loading, view(UiState(phase = Phase.Loading)))
        assertEquals(CarView.Finding, view(UiState(findingRoad = true)))
    }

    @Test
    fun anOpenRouteCanBeStarted() {
        val shown = view(UiState(phase = Phase.Ready, route = route))
        assertEquals(CarView.Preview("Test", tens(900.0, Preferences()), canStart = true, problem = null), shown)
    }

    @Test
    fun aRouteAgainstTheTrafficIsNotStartedFromTheCar() {
        val wrongWay = RouteProblem(ProblemKind.WRONG_WAY, 100.0, 150.0, masp, null, line)
        val check = RouteCheckState(route = route, check = RouteCheck(listOf(wrongWay), 900.0, 900.0, true))
        val shown = view(UiState(phase = Phase.Ready, route = route, routeCheck = check)) as CarView.Preview
        assertEquals(false, shown.canStart)
        assertEquals(false, CarCommand.Start in carCommands(shown))
    }

    @Test
    fun severalRoadRoutesAreChosenAmong() {
        val choice = RoadChoice(ByteArray(0), line, 60.0, 1_000.0, false, false, emptyList())
        val plan = RoadPlan(choices = listOf(choice, choice), selected = 1, choosing = true)
        assertEquals(CarView.Choosing(1, 2, tens(1_000.0, Preferences()), seconds = 60L), view(UiState(plan = plan)))
        // While the phone looks at one that is blocked, the car does not start another.
        val looking = plan.copy(blocked = listOf(BlockedWay(choice.copy(lengthM = 2_000.0), emptyList())), looked = 0)
        val shown = view(UiState(plan = looking)) as CarView.Choosing
        assertEquals(tens(2_000.0, Preferences()), shown.length)
        assertEquals(false, CarCommand.Go in carCommands(shown))
    }

    @Test
    fun aTripShowsTheTurnAndWholeMinutesLeft() {
        val shown = view(driving, fix(distance = 42.0)) as CarView.Driving
        assertEquals(CarTurn(Sign.LEFT, Sign.RIGHT, tens(40.0, Preferences()), "Avenida", null, null, null), shown.turn)
        assertEquals(120L, shown.secondsLeft)
        assertEquals("Test", shown.destination)
    }

    @Test
    fun positionsThatLookTheSameGiveTheSameView() {
        assertEquals(view(driving, fix(41.0, timeLeft = 90.0)), view(driving, fix(43.0, timeLeft = 89.0)))
    }

    @Test
    fun withoutAPositionThereIsNoTurnAndNoTime() {
        val shown = view(driving) as CarView.Driving
        assertNull(shown.turn)
        assertNull(shown.secondsLeft)
    }

    @Test
    fun aPausedOrLostTripShowsNoOldTurn() {
        for (state in listOf(driving.copy(paused = true), driving.copy(signalLost = true))) {
            val shown = view(state, fix()) as CarView.Driving
            assertNull(shown.turn)
        }
    }

    @Test
    fun aTripUnderWayIsShownEvenWithTheFirstRunUnanswered() {
        assertEquals(true, view(driving, fix(), setUp = false) is CarView.Driving)
    }

    @Test
    fun theEndOfTheTripIsSaid() {
        assertEquals(CarView.Arrived("Test"), view(UiState(phase = Phase.Arrived, route = route)))
    }

    @Test
    fun whatFollowsIsOfferedOnlyWithATurnAheadAndAVoice() {
        val offered = { state: UiState -> CarCommand.Follows in carCommands(view(state, fix())) }

        assertEquals(true, offered(driving))
        assertEquals(false, offered(driving.copy(signalLost = true)))
        assertEquals(false, offered(driving.copy(preferences = driving.preferences.copy(muted = true))))
    }

    @Test
    fun aTripHasStopPauseAndSound() {
        val paused = view(driving.copy(paused = true), fix())
        assertEquals(listOf(CarCommand.Stop, CarCommand.Resume, CarCommand.Mute), carCommands(paused))
    }

    /** The strip is set against its far edge, so what counts is the place from the end. */
    @Test
    fun aSecondTapOnPauseNeverFallsOnStop() {
        val away = fix().copy(next = null, wayBackOffered = true)
        val muted = driving.copy(preferences = driving.preferences.copy(muted = true))
        for ((state, fix) in listOf(driving to fix(), driving to away, muted to fix())) {
            val before = carCommands(view(state, fix)).reversed()
            val after = carCommands(view(state.copy(paused = true), fix)).reversed()
            assertEquals(before.indexOf(CarCommand.Pause), after.indexOf(CarCommand.Resume))
            assertEquals(before.indexOf(CarCommand.Stop), after.indexOf(CarCommand.Stop))
        }
    }

    @Test
    fun aRouteTellsItsTimeOnlyWhenTheServiceDid() {
        val ready = { seconds: Double? -> view(UiState(phase = Phase.Ready, route = route.copy(seconds = seconds))) as CarView.Preview }

        assertEquals(960L, ready(910.0).seconds)
        assertNull(ready(null).seconds)
        assertNull(ready(0.0).seconds)
    }

    @Test
    fun aRouteJustCalculatedTellsTheTimeOfItsChoiceAndAnImportedOneDoesNot() {
        val choice = RoadChoice(ByteArray(0), line, 600.0, 900.0, false, false, emptyList())
        val plan = RoadPlan(choices = listOf(choice))
        val ready = { calculated: Boolean ->
            view(UiState(phase = Phase.Ready, route = route.copy(calculated = calculated), plan = plan)) as CarView.Preview
        }

        assertEquals(600L, ready(true).seconds)
        assertNull(ready(false).seconds)
    }

    @Test
    fun aRouteReadyOffersToStartAndToClose() {
        val shown = view(UiState(phase = Phase.Ready, route = route))
        assertEquals(listOf(CarCommand.Start, CarCommand.Close), carCommands(shown))
    }

    @Test
    fun noViewHasMoreButtonsThanTheTemplateTakes() {
        val views =
            listOf(
                CarView.Connecting,
                view(UiState()),
                view(UiState(phase = Phase.Ready, route = route)),
                view(driving, fix()),
                view(UiState(phase = Phase.Arrived, route = route)),
            )
        for (shown in views) assertEquals(true, carCommands(shown).size in 1..4)
    }

    @Test
    fun eachProblemHasWordsForTheCar() {
        assertEquals(R.string.car_problem_permission, carProblemText(Problem.NoLocation))
        assertEquals(R.string.car_problem_no_road, carProblemText(Problem.NoRoadAround))
        assertEquals(R.string.car_problem_other, carProblemText(Problem.BadFile))
    }

    @Test
    fun onTheWayToAChargerTheButtonNamesIt() {
        val charger = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
        val off = view(driving.copy(charger = charger), fix().copy(next = null, wayBackOffered = true))

        assertEquals(CarCommand.WayBack, carCommands(off).first())
        assertEquals(R.string.ev_way_ask, CarCommand.WayBack.labelIn(off))
        assertEquals(R.string.way_back, CarCommand.WayBack.labelIn(view(driving, fix())))
        assertEquals(R.string.stop, CarCommand.Stop.labelIn(off))
    }

    @Test
    fun theWayBackIsOnTheCarScreenWhileItIsOffered() {
        val off = view(driving, fix().copy(next = null, wayBackOffered = true))

        assertEquals(listOf(CarCommand.WayBack, CarCommand.Stop, CarCommand.Pause, CarCommand.Mute), carCommands(off))
        assertEquals(false, CarCommand.WayBack in carCommands(view(driving, fix())))
        assertEquals(4, carCommands(view(driving, fix().copy(wayBackOffered = true))).size)
    }
}
