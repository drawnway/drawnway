package app.drawnway.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Test

/** The contrasts of the screens, by the formula of the WCAG: 4.5 for text and 3 for what is not. */
class ThemeContrastTest {
    private fun contrast(
        one: Color,
        other: Color,
    ): Double {
        val (dark, light) = listOf(one.luminance(), other.luminance()).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun ColorScheme.surfaces() =
        mapOf(
            "background" to background,
            "surface" to surface,
            "low" to surfaceContainerLow,
            "container" to surfaceContainer,
            "high" to surfaceContainerHigh,
            "highest" to surfaceContainerHighest,
        )

    /** What is written, on what, and the least it may stand out. */
    private fun ColorScheme.pairs(): List<Triple<String, Pair<Color, Color>, Double>> =
        listOf(
            Triple("on primary", onPrimary to primary, TEXT),
            Triple("on primary container", onPrimaryContainer to primaryContainer, TEXT),
            Triple("on secondary container", onSecondaryContainer to secondaryContainer, TEXT),
            Triple("on error", onError to error, TEXT),
            Triple("on inverse surface", inverseOnSurface to inverseSurface, TEXT),
            Triple("action on inverse surface", inversePrimary to inverseSurface, TEXT),
        ) +
            surfaces().flatMap { (name, under) ->
                listOf(
                    Triple("text on $name", onSurface to under, TEXT),
                    Triple("second text on $name", onSurfaceVariant to under, TEXT),
                    Triple("action on $name", primary to under, TEXT),
                    Triple("error on $name", error to under, TEXT),
                    Triple("outline on $name", outline to under, SHAPE),
                )
            }

    @Test
    fun everyTextAndOutlineStandsOutInEveryTheme() {
        val faint =
            listOf(false, true).flatMap { dark ->
                listOf(false, true).flatMap { clear ->
                    colorsFor(dark, clear).pairs().mapNotNull { (what, colors, least) ->
                        val found = contrast(colors.first, colors.second)
                        "dark=$dark clear=$clear $what: %.2f".format(found).takeIf { found < least }
                    }
                }
            }
        assertEquals(faint.joinToString("\n"), 0, faint.size)
    }

    @Test
    fun whatIsReadWhileDrivingStandsOutMore() {
        for (hud in listOf(DayHud, NightHud)) {
            assertEquals(true, contrast(hud.onSurface, hud.surface) >= DRIVING)
            assertEquals(true, contrast(hud.secondary, hud.surface) >= TEXT)
            assertEquals(true, contrast(hud.onWarning, hud.warning) >= DRIVING)
        }
    }

    private companion object {
        const val TEXT = 4.5
        const val SHAPE = 3.0
        const val DRIVING = 7.0
    }
}
