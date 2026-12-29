package app.drawnway.car

import android.app.Presentation
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Surface
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

private const val DISPLAY_NAME = "drawnway-car-map"

/** The most zoom levels the buttons of the car add to or take from what the speed asks for. */
private const val ZOOM_LIMIT = 3

/**
 * Draws the map of the phone on the surface the host lends: a private display on that surface
 * holds a window with the same map view and layers. Main thread only.
 */
internal class CarMapSurface(
    private val carContext: CarContext,
    private val car: CarSession,
) : SurfaceCallback {
    private var container: SurfaceContainer? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    private var width by mutableIntStateOf(0)
    private var height by mutableIntStateOf(0)
    private var visible by mutableStateOf(Rect())
    private var dark by mutableStateOf(false)
    private var closer by mutableIntStateOf(0)

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        close()
        val surface = surfaceContainer.surface ?: return
        if (surfaceContainer.width > 0 && surfaceContainer.height > 0 && surfaceContainer.dpi > 0) {
            showOn(surface, surfaceContainer)
        } else {
            surface.release()
        }
    }

    private fun showOn(
        surface: Surface,
        surfaceContainer: SurfaceContainer,
    ) {
        container = surfaceContainer
        width = surfaceContainer.width
        height = surfaceContainer.height
        dark = carContext.isDarkMode
        val created =
            carContext
                .getSystemService(DisplayManager::class.java)
                .createVirtualDisplay(
                    DISPLAY_NAME,
                    surfaceContainer.width,
                    surfaceContainer.height,
                    surfaceContainer.dpi,
                    surface,
                    0,
                ) ?: return
        display = created
        presentation = show(created)
    }

    private fun show(on: VirtualDisplay): Presentation {
        val window = Presentation(carContext, on.display)
        val view = ComposeView(window.context)
        window.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(car)
            it.setViewTreeSavedStateRegistryOwner(car)
        }
        view.setViewTreeLifecycleOwner(car)
        view.setViewTreeSavedStateRegistryOwner(car)
        view.setContent {
            val service by car.service.collectAsStateWithLifecycle()
            service?.let { CarMap(it.session, CarMapView(IntSize(width, height), visible, dark, closer)) }
        }
        window.setContentView(view)
        window.show()
        return window
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        visible = Rect(visibleArea)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        close()
        surfaceContainer.surface?.release()
    }

    fun themeChanged() {
        dark = carContext.isDarkMode
    }

    fun zoom(steps: Int) {
        closer = (closer + steps).coerceIn(-ZOOM_LIMIT, ZOOM_LIMIT)
    }

    /** Gives back the window, the display and the surface, in that order. */
    fun close() {
        presentation?.dismiss()
        presentation = null
        display?.release()
        display = null
        container?.surface?.release()
        container = null
    }
}
