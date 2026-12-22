package app.drawnway.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Colors of what is read while driving. They sit over the map, not on a screen surface. */
@Immutable
data class HudColors(
    val surface: Color,
    val onSurface: Color,
    val secondary: Color,
    val warning: Color,
    val onWarning: Color,
)

/** The dark blue of the text, the HUD, the vehicle outline and the casing of the route line. */
internal val Navy = Color(0xFF0F1B2D)

/** The color of the route line. No vehicle color is this green, so the two never blend. */
internal val RouteGreen = Color(0xFF22C55E)

/** The part of the route already driven. */
internal val TraveledGray = Color(0xFF8B95A5)

private val LightColors =
    lightColorScheme(
        primary = Color(0xFF15803D),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFDCFCE7),
        onPrimaryContainer = Color(0xFF14532D),
        tertiary = Color(0xFF0F766E),
        background = Color(0xFFF4F7FA),
        onBackground = Navy,
        surface = Color(0xFFFFFFFF),
        onSurface = Navy,
        onSurfaceVariant = Color(0xFF435468),
        error = Color(0xFFB91C1C),
        onError = Color(0xFFFFFFFF),
        outline = Color(0xFF667A90),
        outlineVariant = Color(0xFFD5DEE8),
    )

private val DarkColors =
    darkColorScheme(
        primary = RouteGreen,
        onPrimary = Color(0xFF052E16),
        primaryContainer = Color(0xFF14532D),
        onPrimaryContainer = Color(0xFFDCFCE7),
        tertiary = Color(0xFF5EEAD4),
        background = Color(0xFF0B1522),
        onBackground = Color(0xFFE8EEF5),
        surface = Navy,
        onSurface = Color(0xFFE8EEF5),
        onSurfaceVariant = Color(0xFFA3B4C6),
        error = Color(0xFFF87171),
        onError = Color(0xFF7F1D1D),
        outline = Color(0xFF5E7388),
        outlineVariant = Color(0xFF243B52),
    )

private val DayHud =
    HudColors(
        surface = Navy,
        onSurface = Color(0xFFFFFFFF),
        secondary = Color(0xFFA3B4C6),
        warning = Color(0xFFFBBF24),
        onWarning = Navy,
    )

private val NightHud = DayHud.copy(surface = Color(0xFF16324A), onSurface = Color(0xFFE8EEF5))

val LocalHudColors = staticCompositionLocalOf { DayHud }

/** Whether the app wears its dark colors, which the user can choose apart from the device. */
val LocalDarkTheme = staticCompositionLocalOf { false }

/** The vehicle pictures drawn so far, shared by the map and the settings sheet. */
internal val LocalVehicleBitmaps =
    staticCompositionLocalOf<RenderCache<VehicleKey, ImageBitmap>> {
        error("DrawnwayTheme provides the vehicle pictures")
    }

private const val VEHICLE_CACHE_ENTRIES = 24

/**
 * The app theme. [drawDispatcher] is where vehicle pictures are drawn, a parameter so a test
 * can run them under its own control.
 */
@Composable
fun DrawnwayTheme(
    dark: Boolean = isSystemInDarkTheme(),
    drawDispatcher: CoroutineDispatcher = Dispatchers.Default,
    content: @Composable () -> Unit,
) {
    val vehicleBitmaps =
        remember(drawDispatcher) {
            RenderCache(VEHICLE_CACHE_ENTRIES, drawDispatcher) { key: VehicleKey ->
                renderVehicle(key.shape, key.color, key.sizePx).asImageBitmap()
            }
        }
    CompositionLocalProvider(
        LocalHudColors provides if (dark) NightHud else DayHud,
        LocalDarkTheme provides dark,
        LocalVehicleBitmaps provides vehicleBitmaps,
    ) {
        MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
    }
}
