package pt.escala.offline

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import escala.Shift
import java.time.LocalTime

// Pair each container with its matching content role for readable text in both themes.
internal fun lightScheme(primary: Color, onPrimary: Color, inversePrimary: Color, background: Color, surface: Color) = lightColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = Color(0xFFD9ECFF),
    onPrimaryContainer = Color(0xFF103A69),
    inversePrimary = inversePrimary,
    secondary = Color(0xFF087779),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF6F5),
    onSecondaryContainer = Color(0xFF0E5A60),
    tertiary = Color(0xFF496078),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE5EDF6),
    onTertiaryContainer = Color(0xFF304960),
    background = background,
    onBackground = Color(0xFF122B47),
    surface = surface,
    onSurface = Color(0xFF122B47),
    surfaceVariant = Color(0xFFDDEAF8),
    onSurfaceVariant = Color(0xFF465D79),
    surfaceBright = surface,
    surfaceDim = Color(0xFFE3EEF9),
    surfaceContainerLowest = surface,
    surfaceContainerLow = Color(0xFFF4F9FF),
    surfaceContainer = Color(0xFFEDF5FF),
    surfaceContainerHigh = Color(0xFFE6F0FB),
    surfaceContainerHighest = Color(0xFFDDEAF8),
    inverseSurface = Color(0xFF1D3450),
    inverseOnSurface = Color(0xFFEAF2F8),
    outline = Color(0xFF647B97),
    outlineVariant = Color(0xFFDBE7F4),
    error = Color(0xFFA12B38),
    onError = Color.White,
    errorContainer = Color(0xFFFDE9EB),
    onErrorContainer = Color(0xFF791F2B),
    surfaceTint = primary,
    scrim = Color.Black,
).withFixedColors()

internal fun darkScheme(primary: Color, onPrimary: Color, inversePrimary: Color, background: Color, surface: Color) = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = Color(0xFF213E53),
    onPrimaryContainer = Color(0xFFCEE9F9),
    inversePrimary = inversePrimary,
    secondary = Color(0xFF70D8CC),
    onSecondary = Color(0xFF092E2D),
    secondaryContainer = Color(0xFF1B4546),
    onSecondaryContainer = Color(0xFFB3EAE1),
    tertiary = Color(0xFFB7CEE5),
    onTertiary = Color(0xFF1F354B),
    tertiaryContainer = Color(0xFF31475B),
    onTertiaryContainer = Color(0xFFDBEAF9),
    background = background,
    onBackground = Color(0xFFE7EFF5),
    surface = surface,
    onSurface = Color(0xFFE7EFF5),
    surfaceVariant = Color(0xFF324958),
    onSurfaceVariant = Color(0xFFB6C8D5),
    surfaceBright = Color(0xFF374E5E),
    surfaceDim = background,
    surfaceContainerLowest = Color(0xFF0B141D),
    surfaceContainerLow = Color(0xFF14232F),
    surfaceContainer = Color(0xFF203544),
    surfaceContainerHigh = Color(0xFF294151),
    surfaceContainerHighest = Color(0xFF324958),
    inverseSurface = Color(0xFFE7EFF5),
    inverseOnSurface = Color(0xFF283C4A),
    outline = Color(0xFF8DA3B3),
    outlineVariant = Color(0xFF3E5362),
    error = Color(0xFFFFB3BD),
    onError = Color(0xFF581D28),
    errorContainer = Color(0xFF642A36),
    onErrorContainer = Color(0xFFFFD9DF),
    surfaceTint = primary,
    scrim = Color.Black,
).withFixedColors()

// Fixed roles use the same pairs in both modes.
private fun ColorScheme.withFixedColors() = copy(
    primaryFixed = Color(0xFFCEE9F9),
    primaryFixedDim = Color(0xFFA8D8EE),
    onPrimaryFixed = Color(0xFF0B2B40),
    onPrimaryFixedVariant = Color(0xFF1D5679),
    secondaryFixed = Color(0xFFBDEDE5),
    secondaryFixedDim = Color(0xFF98DBD1),
    onSecondaryFixed = Color(0xFF092E2D),
    onSecondaryFixedVariant = Color(0xFF115F59),
    tertiaryFixed = Color(0xFFD9E8F7),
    tertiaryFixedDim = Color(0xFFB7CEE5),
    onTertiaryFixed = Color(0xFF1F354B),
    onTertiaryFixedVariant = Color(0xFF304960),
)

private val defaultType = Typography()
internal val compactLabel = defaultType.labelSmall.copy(fontSize = 10.sp, letterSpacing = 0.sp)
private val appTypography = defaultType.copy(
    headlineLarge = defaultType.headlineLarge.copy(
        fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "'tnum'",
    ),
    headlineMedium = defaultType.headlineMedium.copy(
        fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "'tnum'",
    ),
    headlineSmall = defaultType.headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleLarge = defaultType.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = defaultType.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = defaultType.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = defaultType.labelMedium.copy(fontWeight = FontWeight.SemiBold),
)

private val appShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

internal object ScreenSpacing {
    val compact = 8.dp
    val content = 12.dp
    val gutter = 16.dp
    val section = 16.dp
    val touchTarget = 48.dp
    val maxWidth = 720.dp
}

// The six indices are persisted in place settings.
internal val paletteNames = listOf("Verde", "Azul", "Violeta", "Laranja", "Rosa", "Petróleo")

private val lightPlaces = listOf(
    PlaceColors(Color(0xFF255A44), Color(0xFFE5F0E8)),
    PlaceColors(Color(0xFF385687), Color(0xFFE6EDF7)),
    PlaceColors(Color(0xFF614A78), Color(0xFFF0E9F4)),
    PlaceColors(Color(0xFF815024), Color(0xFFF7ECDB)),
    PlaceColors(Color(0xFF804359), Color(0xFFF6E8EE)),
    PlaceColors(Color(0xFF25616A), Color(0xFFDFEEF0)),
)
private val darkPlaces = listOf(
    PlaceColors(Color(0xFFA1D9B9), Color(0xFF283D31)),
    PlaceColors(Color(0xFFB6CBF4), Color(0xFF2C3B55)),
    PlaceColors(Color(0xFFD6BEEB), Color(0xFF45354E)),
    PlaceColors(Color(0xFFF0C69C), Color(0xFF503A2A)),
    PlaceColors(Color(0xFFEFB9CD), Color(0xFF4E3440)),
    PlaceColors(Color(0xFFA5D9DF), Color(0xFF2A4147)),
)
internal enum class ShiftPeriod(val label: String) {
    MORNING("Manhã"), AFTERNOON("Tarde"), NIGHT("Noite"), OFF("Folga")
}

// Labels describe the source's local schedule times. Payroll and export use the original interval.
internal fun shiftPeriod(shift: Shift): ShiftPeriod {
    val start = shift.startLocalDateTime
    val end = shift.endLocalDateTime
    return when {
        end > start.toLocalDate().plusDays(1).atStartOfDay() -> ShiftPeriod.NIGHT
        start.hour < 6 || start.hour >= 20 -> ShiftPeriod.NIGHT
        start.hour < 12 -> ShiftPeriod.MORNING
        else -> ShiftPeriod.AFTERNOON
    }
}

internal data class SemanticColors(
    val morning: PlaceColors,
    val afternoon: PlaceColors,
    val night: PlaceColors,
    val off: PlaceColors,
    val warning: PlaceColors,
    val conflict: PlaceColors,
    val success: PlaceColors,
)

internal val lightSemanticColors = SemanticColors(
    morning = PlaceColors(Color(0xFF254F80), Color(0xFFDEECFC)),
    afternoon = PlaceColors(Color(0xFF0D5A52), Color(0xFFD4EFE9)),
    night = PlaceColors(Color(0xFF5E487C), Color(0xFFECE5F5)),
    off = PlaceColors(Color(0xFF505D68), Color(0xFFEDF0F3)),
    warning = PlaceColors(Color(0xFF69490B), Color(0xFFFFF0CE)),
    conflict = PlaceColors(Color(0xFF802638), Color(0xFFFCE5EB)),
    success = PlaceColors(Color(0xFF23593B), Color(0xFFE1F2E7)),
)
internal val darkSemanticColors = SemanticColors(
    morning = PlaceColors(Color(0xFFB6D6FF), Color(0xFF243B56)),
    afternoon = PlaceColors(Color(0xFFA0E5D8), Color(0xFF183F3C)),
    night = PlaceColors(Color(0xFFDBC9F7), Color(0xFF3E3350)),
    off = PlaceColors(Color(0xFFC2CCD4), Color(0xFF303B44)),
    warning = PlaceColors(Color(0xFFFFD996), Color(0xFF4A381A)),
    conflict = PlaceColors(Color(0xFFFFBBCB), Color(0xFF552737)),
    success = PlaceColors(Color(0xFFACDFBD), Color(0xFF244432)),
)

private val LocalPlacePalette = staticCompositionLocalOf { lightPlaces }
private val LocalSemanticColors = staticCompositionLocalOf { lightSemanticColors }
internal val LocalPickerContext = staticCompositionLocalOf<Context?> { null }

@Composable internal fun paletteColors(index: Int): PlaceColors {
    val palette = LocalPlacePalette.current
    return palette[index.coerceIn(palette.indices)]
}

@Composable internal fun shiftPeriodColors(period: ShiftPeriod): PlaceColors = with(LocalSemanticColors.current) {
    when (period) {
        ShiftPeriod.MORNING -> morning
        ShiftPeriod.AFTERNOON -> afternoon
        ShiftPeriod.NIGHT -> night
        ShiftPeriod.OFF -> off
    }
}

@Composable internal fun successColors(): PlaceColors = LocalSemanticColors.current.success

@Composable internal fun warningColors(): PlaceColors = LocalSemanticColors.current.warning

@Composable internal fun conflictColors(): PlaceColors = LocalSemanticColors.current.conflict

@Composable
internal fun SemanticBadge(label: String, palette: PlaceColors, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = palette.background,
        contentColor = palette.foreground,
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = ScreenSpacing.compact, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable fun EscalaTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val deviceMode = LocalConfiguration.current.uiMode
    val themedContext = remember(context, deviceMode, darkTheme) {
        ContextThemeWrapper(context, R.style.Theme_EntreTurnos).apply {
            applyOverrideConfiguration(Configuration().apply {
                uiMode = (deviceMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (darkTheme) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            })
        }
    }
    val scheme = remember(themedContext, darkTheme) {
        val primary = Color(themedContext.getColor(R.color.entreturnos_primary))
        val onPrimary = Color(themedContext.getColor(R.color.entreturnos_on_primary))
        val inversePrimary = Color(themedContext.getColor(R.color.entreturnos_inverse_primary))
        val background = Color(themedContext.getColor(R.color.entreturnos_background))
        val surface = Color(themedContext.getColor(R.color.entreturnos_surface))
        if (darkTheme) darkScheme(primary, onPrimary, inversePrimary, background, surface)
        else lightScheme(primary, onPrimary, inversePrimary, background, surface)
    }
    val activity = context.hostActivity() as? MainActivity
    DisposableEffect(activity, darkTheme) {
        activity?.applyAppearance(darkTheme)
        onDispose { }
    }
    CompositionLocalProvider(
        LocalPlacePalette provides if (darkTheme) darkPlaces else lightPlaces,
        LocalSemanticColors provides if (darkTheme) darkSemanticColors else lightSemanticColors,
        LocalPickerContext provides themedContext,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = appShapes, typography = appTypography, content = content)
    }
}
