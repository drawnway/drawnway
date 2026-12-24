package app.drawnway.car

import android.content.Context
import androidx.car.app.CarContext
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback

/**
 * Tells the host that a trip runs and what comes next, for the instrument cluster and so that
 * only one navigation app guides at a time. Main thread only.
 */
internal class CarTripReporter(
    private val carContext: CarContext,
    /** The host wants the guidance to end, as when another app starts to navigate. */
    onStopAsked: () -> Unit,
    onSimulate: () -> Unit,
) {
    private val manager = carContext.getCarService(NavigationManager::class.java)
    private var navigating = false

    init {
        manager.setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    navigating = false
                    onStopAsked()
                }

                override fun onAutoDriveEnabled() = onSimulate()
            },
        )
    }

    fun report(
        view: CarView,
        words: Context,
    ) {
        if (view !is CarView.Driving) {
            end()
            return
        }
        manager.navigationStarted()
        navigating = true
        manager.updateTrip(carTrip(carContext, words, view))
    }

    fun close() {
        end()
        manager.clearNavigationManagerCallback()
    }

    private fun end() {
        if (!navigating) return
        navigating = false
        manager.navigationEnded()
    }
}
