package app.drawnway.car

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.os.IBinder
import android.os.LocaleList
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import app.drawnway.DriveSession
import app.drawnway.NavigationService
import app.drawnway.Phase
import app.drawnway.PreferenceStore
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.ui.blocksTheApp
import app.drawnway.ui.welcomeStep
import app.drawnway.withLocales
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * One visit of the app to a car screen. It binds to the service the phone uses, so there is one
 * trip and one core. Ending the visit only unbinds: a trip under way goes on.
 */
internal class CarSession :
    Session(),
    SavedStateRegistryOwner {
    private val savedState = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedState.savedStateRegistry

    private val connected = MutableStateFlow<NavigationService?>(null)
    val service = connected.asStateFlow()
    private var bound = false
    private var answered = false

    /** Set by the host to try the app with no car: every trip started after it drives itself. */
    var simulates = false
        private set

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName,
                binder: IBinder,
            ) {
                connected.value = (binder as NavigationService.LocalBinder).service
            }

            override fun onServiceDisconnected(name: ComponentName) {
                connected.value = null
            }
        }

    private val map by lazy { CarMapSurface(carContext, this) }

    init {
        savedState.performRestore(null)
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext
        bound = app.bindService(Intent(app, NavigationService::class.java), connection, Context.BIND_AUTO_CREATE)
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) = leave()
            },
        )
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(map)
        lifecycleScope.launch { follow() }
        take(intent)
        return MainCarScreen(carContext, this)
    }

    override fun onNewIntent(intent: Intent) = take(intent)

    override fun onCarConfigurationChanged(newConfiguration: Configuration) = map.themeChanged()

    fun zoom(steps: Int) = map.zoom(steps)

    /** Whether the first run on the phone is past what has to be answered before anything is used. */
    fun setUp(): Boolean {
        // Once answered it stays answered, and this is asked with each position.
        if (!answered) {
            val store = PreferenceStore(carContext)
            answered = !welcomeStep(store.termsAccepted, store.lookupsAsked, tourSeen = true).blocksTheApp()
        }
        return answered
    }

    /** The car context in the language chosen in the app, read from what is kept while the trip is not connected yet. */
    fun localized(state: UiState?): Context {
        val preferences = state?.preferences ?: PreferenceStore(carContext).read()
        val tag = preferences.language?.tag ?: return carContext
        return carContext.withLocales(LocaleList.forLanguageTags(tag))
    }

    fun start() {
        val service = connected.value ?: return
        service.session.freeNext = false
        service.session.demoNext = simulates
        service.requestStart()
    }

    fun toast(text: Int) {
        CarToast
            .makeText(
                carContext,
                localized(
                    connected.value
                        ?.session
                        ?.state
                        ?.value,
                ).getString(text),
                CarToast.LENGTH_LONG,
            ).show()
    }

    private suspend fun follow() {
        service.collectLatest { service ->
            val session = service?.session ?: return@collectLatest
            session.syncLanguage()
            reportTrip(service, session)
        }
    }

    /** Keeps the host, the cluster and the phone told of what the car shows, until this is cancelled. */
    private suspend fun reportTrip(
        service: NavigationService,
        session: DriveSession,
    ) {
        val reporter =
            CarTripReporter(
                carContext,
                onStopAsked = service::yieldNavigation,
                onSimulate = { simulates = true },
            )
        try {
            coroutineScope {
                launch {
                    lifecycle.currentStateFlow.collect { session.onCarScreen.value = it.isAtLeast(Lifecycle.State.STARTED) }
                }
                combine(session.state, session.drive) { state, current -> carView(state, current, setUp()) }
                    .distinctUntilChanged()
                    .collect { reporter.report(it, localized(session.state.value)) }
            }
        } finally {
            session.onCarScreen.value = false
            reporter.close()
        }
    }

    /** A request to navigate, from a voice assistant or another app. A trip under way is never replaced. */
    private fun take(intent: Intent) {
        if (intent.action != CarContext.ACTION_NAVIGATE) return
        val wanted = intent.dataString?.let(::carDestination) ?: return
        lifecycleScope.launch {
            val session = service.filterNotNull().first().session
            when {
                !setUp() -> toast(R.string.car_setup_title)
                session.state.value.phase == Phase.Driving -> toast(R.string.car_stop_first)
                else -> go(session, wanted)
            }
        }
    }

    private fun go(
        session: DriveSession,
        wanted: CarDestination,
    ) {
        val screens = carContext.getCarService(ScreenManager::class.java)
        screens.popToRoot()
        session.dropDestination()
        when (wanted) {
            is CarDestination.Named -> {
                screens.push(CarSearchScreen(carContext, this, session, wanted.query))
            }

            is CarDestination.At -> {
                // Refused, it must not lead to the place that was on screen before it.
                val refused = session.places.show(wanted.address, typed = false)
                val place = session.state.value.place
                if (refused != null || place == null) toast(R.string.car_problem_other) else session.roadTrips.routeTo(place)
            }
        }
    }

    private fun leave() {
        map.close()
        if (bound) carContext.applicationContext.unbindService(connection)
        bound = false
        connected.value = null
    }
}

/** Leaves the route open and the one being looked for, so that another destination can be asked for. */
internal fun DriveSession.dropDestination() {
    roadTrips.giveUp()
    closeRoute()
    places.close()
}
