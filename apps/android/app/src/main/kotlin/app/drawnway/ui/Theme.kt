package app.drawnway.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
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
import androidx.compose.ui.unit.dp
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

/** The dark blue of the text, the HUD and the vehicle outline. */
internal val Navy = Color(0xFF0F1B2D)

/** The green of the brand and of the buttons. The route on the map is not this color: parks are green too. */
internal val BrandGreen = Color(0xFF22C55E)

/** The color of the route line. Nothing on the map and no vehicle is violet, so it never blends. */
internal val RouteViolet = Color(0xFF5B21B6)
internal val RouteVioletNight = Color(0xFFC4B5FD)

/** The color of the route in the panels, and what lies under a row that stands for it. */
@Composable
internal fun routeColor(): Color = if (LocalDarkTheme.current) RouteVioletNight else RouteViolet

@Composable
internal fun routeTint(): Color = if (LocalDarkTheme.current) TintVioletNight else TintViolet

private val TintViolet = Color(0xFFEDE9FE)
private val TintVioletNight = Color(0xFF2E2358)

/** What the route line lies in at night, apart from the roads. By day it is white. */
private val CasingVioletNight = Color(0xFF2E1065)

/** The part of the route already driven. */
internal val TraveledGray = Color(0xFF8B95A5)

private val LightColors =
    lightColorScheme(
        primary = Color(0xFF147739),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFDCFCE7),
        onPrimaryContainer = Color(0xFF14532D),
        // A color left out falls back to the violet of the toolkit.
        secondaryContainer = Color(0xFFDCE7F1),
        onSecondaryContainer = Color(0xFF0F1B2D),
        surfaceVariant = Color(0xFFE4EAF1),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF7F9FB),
        surfaceContainer = Color(0xFFF1F4F8),
        surfaceContainerHigh = Color(0xFFEAEFF4),
        surfaceContainerHighest = Color(0xFFE4EAF1),
        tertiary = Color(0xFF0F766E),
        background = Color(0xFFF4F7FA),
        onBackground = Navy,
        surface = Color(0xFFFFFFFF),
        onSurface = Navy,
        onSurfaceVariant = Color(0xFF435468),
        error = Color(0xFFB91C1C),
        onError = Color(0xFFFFFFFF),
        inverseSurface = Navy,
        inverseOnSurface = Color(0xFFE8EEF5),
        inversePrimary = BrandGreen,
        outline = Color(0xFF667A90),
        outlineVariant = Color(0xFFD5DEE8),
    )

private val DarkColors =
    darkColorScheme(
        primary = BrandGreen,
        onPrimary = Color(0xFF052E16),
        primaryContainer = Color(0xFF14532D),
        onPrimaryContainer = Color(0xFFDCFCE7),
        // A color left out falls back to the violet of the toolkit.
        secondaryContainer = Color(0xFF24405C),
        onSecondaryContainer = Color(0xFFE8EEF5),
        surfaceVariant = Color(0xFF1D3046),
        surfaceContainerLowest = Color(0xFF0B1522),
        surfaceContainerLow = Color(0xFF122034),
        surfaceContainer = Color(0xFF15263B),
        surfaceContainerHigh = Color(0xFF1A2D44),
        surfaceContainerHighest = Color(0xFF20354E),
        tertiary = Color(0xFF5EEAD4),
        background = Color(0xFF0B1522),
        onBackground = Color(0xFFE8EEF5),
        surface = Navy,
        onSurface = Color(0xFFE8EEF5),
        onSurfaceVariant = Color(0xFFA3B4C6),
        error = Color(0xFFF87171),
        onError = Color(0xFF621616),
        inverseSurface = Color(0xFFE8EEF5),
        inverseOnSurface = Navy,
        inversePrimary = Color(0xFF147739),
        outline = Color(0xFF6C8093),
        outlineVariant = Color(0xFF243B52),
    )

internal val DayHud =
    HudColors(
        surface = Navy,
        onSurface = Color(0xFFFFFFFF),
        secondary = Color(0xFFA3B4C6),
        warning = Color(0xFFFBBF24),
        onWarning = Navy,
    )

internal val NightHud = DayHud.copy(surface = Color(0xFF16324A), onSurface = Color(0xFFE8EEF5))

val LocalHudColors = staticCompositionLocalOf { DayHud }

/** The color of the route line still to drive. */
internal val LocalRouteColor = staticCompositionLocalOf { RouteViolet }

/** The color around the route line, between it and the map. */
internal val LocalRouteCasing = staticCompositionLocalOf { Color.White }

// For eyes that tell red from green poorly: blue for the way and for what is chosen, orange for
// what is wrong. The two differ in lightness too, so they hold apart with no color seen at all.
internal val RouteBlue = Color(0xFF005A9C)
internal val RouteBlueNight = Color(0xFF8CCBF2)
private val ClearBlueNight = Color(0xFF56B4E9)
private val ClearOrange = Color(0xFFE69F00)

private val LightClearColors =
    LightColors.copy(
        primary = Color(0xFF005A9C),
        primaryContainer = Color(0xFFD6E9F8),
        onPrimaryContainer = Color(0xFF00344F),
        inversePrimary = ClearBlueNight,
        error = Color(0xFFA84300),
    )

private val DarkClearColors =
    DarkColors.copy(
        primary = ClearBlueNight,
        onPrimary = Color(0xFF00263A),
        primaryContainer = Color(0xFF004A75),
        onPrimaryContainer = Color(0xFFD6E9F8),
        inversePrimary = Color(0xFF005A9C),
        error = ClearOrange,
        onError = Color(0xFF3A2500),
    )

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
    /** Colors that do not ask the eye to tell red from green. */
    clearColors: Boolean = false,
    drawDispatcher: CoroutineDispatcher = Dispatchers.Default,
    content: @Composable () -> Unit,
) {
    val vehicleBitmaps =
        remember(drawDispatcher) {
            RenderCache(VEHICLE_CACHE_ENTRIES, drawDispatcher) { key: VehicleKey ->
                renderVehicle(key.look, key.sizePx).asImageBitmap()
            }
        }
    CompositionLocalProvider(
        LocalHudColors provides (if (dark) NightHud else DayHud).let { if (clearColors) it.copy(warning = ClearOrange) else it },
        LocalRouteColor provides routeColor(dark, clearColors),
        LocalRouteCasing provides routeCasing(dark, clearColors),
        LocalDarkTheme provides dark,
        LocalVehicleBitmaps provides vehicleBitmaps,
    ) {
        MaterialTheme(colorScheme = colorsFor(dark, clearColors), shapes = AppShapes, content = content)
    }
}

/** Two forms and no more: what is tapped to act is a pill, and what holds something has soft corners. */
private val AppShapes =
    Shapes(
        // Text fields and the menus that drop down.
        extraSmall = RoundedCornerShape(16.dp),
        // Chips.
        small = CircleShape,
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

private fun routeColor(
    dark: Boolean,
    clearColors: Boolean,
): Color =
    when {
        clearColors -> if (dark) RouteBlueNight else RouteBlue
        dark -> RouteVioletNight
        else -> RouteViolet
    }

private fun routeCasing(
    dark: Boolean,
    clearColors: Boolean,
): Color =
    when {
        !dark -> Color.White
        clearColors -> Navy
        else -> CasingVioletNight
    }

/** The color of the route where the background is always the navy of the brand, as in the notification. */
internal fun routeColorOnNavy(clearColors: Boolean): Color = if (clearColors) RouteBlueNight else RouteVioletNight

internal fun colorsFor(
    dark: Boolean,
    clearColors: Boolean,
) = when {
    clearColors -> if (dark) DarkClearColors else LightClearColors
    dark -> DarkColors
    else -> LightColors
}
