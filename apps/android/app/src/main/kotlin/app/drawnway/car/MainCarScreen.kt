package app.drawnway.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.drawnway.DriveSession
import app.drawnway.NavigationService
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.WayBackShown
import app.drawnway.ui.wayBackProblemText
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The map with the route: what comes next, when it ends and what can be done now. */
internal class MainCarScreen(
    carContext: CarContext,
    private val car: CarSession,
) : Screen(carContext) {
    init {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { follow() }
        }
    }

    /** Asks the host for a new template only when what it shows changes. */
    private suspend fun follow() {
        car.service.collectLatest { service ->
            invalidate()
            val session = service?.session ?: return@collectLatest
            combine(session.state, session.drive) { state, current -> carView(state, current, car.setUp()) to state.preferences.language }
                .distinctUntilChanged()
                .collect { invalidate() }
        }
    }

    override fun onGetTemplate(): Template {
        val service = car.service.value
        val state = service?.session?.state?.value
        val view = if (service == null || state == null) CarView.Connecting else viewOf(service, state)
        val templates = CarTemplates(carContext, car.localized(state), ::run, car::zoom)
        return templates.of(view)
    }

    private fun viewOf(
        service: NavigationService,
        state: UiState,
    ): CarView = carView(state, service.session.drive.value, car.setUp())

    private fun run(command: CarCommand) {
        val service = car.service.value
        if (service == null) {
            invalidate()
            return
        }
        val session = service.session
        when (command) {
            CarCommand.Refresh -> invalidate()
            CarCommand.Routes -> screenManager.push(CarRoutesScreen(carContext, car, session))
            CarCommand.Places -> screenManager.push(CarPlacesScreen(carContext, car, session))
            CarCommand.Start -> car.start()
            CarCommand.Close -> session.closeRoute()
            CarCommand.Cancel -> session.roadTrips.actions.cancel()
            CarCommand.Go -> session.roadTrips.actions.go()
            CarCommand.Next -> nextRoute(service)
            CarCommand.Stop -> service.stopNavigation()
            CarCommand.Pause -> session.pause()
            CarCommand.Resume -> session.resume()
            CarCommand.WayBack -> askWay(session)
            CarCommand.Follows -> session.repeatPrompt(following = true)
            CarCommand.Repeat -> session.repeatPrompt(following = false)
            CarCommand.Mute, CarCommand.Unmute -> session.choose { it.copy(muted = command == CarCommand.Mute) }
        }
    }

    private fun askWay(session: DriveSession) {
        val toCharger = session.state.value.toCharger
        lifecycleScope.launch { askWayBack(session.wayBack::ask, session.wayBack.shown, toCharger, car::toast) }
    }

    private fun nextRoute(service: NavigationService) {
        val plan = service.session.state.value.plan
        if (plan.choices.isEmpty()) return
        service.session.roadTrips.actions
            .select((plan.selected + 1) % plan.choices.size)
    }
}

/** Asks at the tap, and says that it is being looked for and why none came: the buttons alone would not change. */
internal suspend fun askWayBack(
    ask: () -> Unit,
    shown: StateFlow<WayBackShown>,
    toCharger: Boolean,
    say: (Int) -> Unit,
) {
    ask()
    say(R.string.road_finding)
    shown.first { !it.asking }.problem?.let { say(wayBackProblemText(it, toCharger)) }
}
