package pt.escala.offline

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import escala.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClinicalThemeTest {
    private fun clinicalTheme(dark: Boolean): Pair<Context, ColorScheme> {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_EntreTurnos)
        val primary = Color(context.getColor(R.color.entreturnos_primary))
        val onPrimary = Color(context.getColor(R.color.entreturnos_on_primary))
        val inversePrimary = Color(context.getColor(R.color.entreturnos_inverse_primary))
        val background = Color(context.getColor(R.color.entreturnos_background))
        val surface = Color(context.getColor(R.color.entreturnos_surface))
        val scheme = if (dark) darkScheme(primary, onPrimary, inversePrimary, background, surface)
        else lightScheme(primary, onPrimary, inversePrimary, background, surface)
        return context to scheme
    }

    @Test fun clinicalPaletteMatchesRequestedLightAndDarkRoles() {
        val (_, light) = clinicalTheme(dark = false)
        val (_, dark) = clinicalTheme(dark = true)
        assertEquals(Color(0xFF1857A4), light.primary)
        assertEquals(Color.White, light.onPrimary)
        assertEquals(Color(0xFF087779), light.secondary)
        assertEquals(Color.White, light.onSecondary)
        assertEquals(Color(0xFFD9ECFF), light.primaryContainer)
        assertEquals(Color(0xFF103A69), light.onPrimaryContainer)
        assertEquals(Color(0xFFDDF6F5), light.secondaryContainer)
        assertEquals(Color(0xFF0E5A60), light.onSecondaryContainer)
        assertEquals(Color.White, light.background)
        assertEquals(Color.White, light.surface)
        assertEquals(Color(0xFF122B47), light.onBackground)
        assertEquals(Color(0xFF122B47), light.onSurface)
        assertEquals(Color(0xFF465D79), light.onSurfaceVariant)
        assertEquals(Color(0xFF647B97), light.outline)
        assertEquals(Color(0xFFDBE7F4), light.outlineVariant)
        assertEquals(Color(0xFFA12B38), light.error)
        assertEquals(Color(0xFFFDE9EB), light.errorContainer)
        assertEquals(Color(0xFF80D4E9), dark.primary)
        assertEquals(Color(0xFF092B35), dark.onPrimary)
        assertEquals(Color(0xFF70D8CC), dark.secondary)
        assertEquals(Color(0xFF0F1923), dark.background)
        assertEquals(Color(0xFF172A38), dark.surface)
        assertEquals(Color(0xFF203544), dark.surfaceContainer)
        assertEquals(Color(0xFFE7EFF5), dark.onSurface)
        assertEquals(Color(0xFFB6C8D5), dark.onSurfaceVariant)
    }

    @Test fun pairedTextMeetsAaContrastInBothThemes() {
        for (dark in listOf(false, true)) {
            val (context, scheme) = clinicalTheme(dark)
            val pairs = with(scheme) {
                mapOf(
                    "primary" to PlaceColors(onPrimary, primary),
                    "primary container" to PlaceColors(onPrimaryContainer, primaryContainer),
                    "secondary" to PlaceColors(onSecondary, secondary),
                    "secondary container" to PlaceColors(onSecondaryContainer, secondaryContainer),
                    "tertiary" to PlaceColors(onTertiary, tertiary),
                    "tertiary container" to PlaceColors(onTertiaryContainer, tertiaryContainer),
                    "background" to PlaceColors(onBackground, background),
                    "surface" to PlaceColors(onSurface, surface),
                    "surface variant" to PlaceColors(onSurfaceVariant, surfaceVariant),
                    "inverse surface" to PlaceColors(inverseOnSurface, inverseSurface),
                    "inverse primary" to PlaceColors(inversePrimary, inverseSurface),
                    "error" to PlaceColors(onError, error),
                    "error container" to PlaceColors(onErrorContainer, errorContainer),
                    "primary fixed" to PlaceColors(onPrimaryFixed, primaryFixed),
                    "primary fixed dim" to PlaceColors(onPrimaryFixedVariant, primaryFixedDim),
                    "secondary fixed" to PlaceColors(onSecondaryFixed, secondaryFixed),
                    "secondary fixed dim" to PlaceColors(onSecondaryFixedVariant, secondaryFixedDim),
                    "tertiary fixed" to PlaceColors(onTertiaryFixed, tertiaryFixed),
                    "tertiary fixed dim" to PlaceColors(onTertiaryFixedVariant, tertiaryFixedDim),
                )
            }
            pairs.forEach { (name, colors) -> assertContrast(name, dark, colors) }
            assertContrast("primary actions on canvas", dark, PlaceColors(scheme.primary, scheme.background))
            assertContrast("monthly estimate", dark, PlaceColors(scheme.primary, scheme.surfaceContainerLow))

            for (surface in with(scheme) { listOf(background, surface, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest) }) {
                assertContrast("secondary text", dark, PlaceColors(scheme.onSurfaceVariant, surface))
                assertContrast("input outline", dark, PlaceColors(scheme.outline, surface), minimum = 3.0)
            }

            val semantic = if (dark) darkSemanticColors else lightSemanticColors
            val statuses = with(semantic) { listOf(morning, afternoon, night, off, warning, conflict, success) }
            assertEquals(statuses.size, statuses.map(PlaceColors::background).distinct().size)
            statuses.forEachIndexed { index, colors -> assertContrast("shift or status $index", dark, colors) }

            val pickerColors = context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorSecondaryInverse))
            try {
                val pickerSelectedText = Color(pickerColors.getColor(0, 0))
                assertContrast("native picker secondary header and active text", dark, PlaceColors(pickerSelectedText, scheme.primary))
            } finally {
                pickerColors.recycle()
            }
        }
    }

    @Test fun shiftPeriodUsesLocalClockAndDistinguishesExactMidnightFromOvernight() {
        fun period(start: String, end: String): ShiftPeriod {
            val from = LocalDateTime.parse(start)
            val to = LocalDateTime.parse(end)
            val shift = Shift("demo-1", "demo", from.toLocalDate(), from, to, 0, null, null, "", emptyList(), "test")
            return shiftPeriod(shift)
        }
        assertEquals(ShiftPeriod.MORNING, period("2032-05-07T06:00", "2032-05-07T12:30"))
        assertEquals(ShiftPeriod.AFTERNOON, period("2032-05-07T12:00", "2032-05-08T00:00"))
        assertEquals(ShiftPeriod.NIGHT, period("2032-05-07T20:00", "2032-05-07T23:00"))
        assertEquals(ShiftPeriod.NIGHT, period("2032-03-27T19:00", "2032-03-28T07:00"))
        assertEquals(ShiftPeriod.NIGHT, period("2032-05-07T05:59", "2032-05-07T14:00"))
    }

    private fun assertContrast(name: String, dark: Boolean, colors: PlaceColors, minimum: Double = 4.5) {
        val foreground = colors.foreground.luminance()
        val background = colors.background.luminance()
        val ratio = (maxOf(foreground, background) + 0.05) / (minOf(foreground, background) + 0.05)
        assertTrue("$name in ${if (dark) "dark" else "light"} has contrast $ratio, needs $minimum", ratio >= minimum)
    }
}
