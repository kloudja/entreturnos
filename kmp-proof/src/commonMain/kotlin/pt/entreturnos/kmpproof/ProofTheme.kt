package pt.entreturnos.kmpproof

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ProofLightColors = lightColorScheme(
    primary = Color(0xFF1857A4),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9ECFF),
    onPrimaryContainer = Color(0xFF103A69),
    secondary = Color(0xFF087779),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF6F5),
    onSecondaryContainer = Color(0xFF0E5A60),
    tertiary = Color(0xFF496078),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE5EDF6),
    onTertiaryContainer = Color(0xFF304960),
    background = Color(0xFFF6FAFF),
    onBackground = Color(0xFF122B47),
    surface = Color.White,
    onSurface = Color(0xFF122B47),
    surfaceVariant = Color(0xFFE6F0FB),
    onSurfaceVariant = Color(0xFF425975),
    outline = Color(0xFF647B97),
    outlineVariant = Color(0xFFDBE7F4),
    error = Color(0xFFA12B38),
    onError = Color.White,
    errorContainer = Color(0xFFFDE9EB),
    onErrorContainer = Color(0xFF791F2B),
)

private val ProofDarkColors = darkColorScheme(
    primary = Color(0xFF80D4E9),
    onPrimary = Color(0xFF092A44),
    primaryContainer = Color(0xFF17406C),
    onPrimaryContainer = Color(0xFFD9ECFF),
    secondary = Color(0xFF70D8CC),
    onSecondary = Color(0xFF092E2D),
    secondaryContainer = Color(0xFF1B4546),
    onSecondaryContainer = Color(0xFFB3EAE1),
    tertiary = Color(0xFFB7CEE5),
    onTertiary = Color(0xFF1F354B),
    background = Color(0xFF0F1B26),
    onBackground = Color(0xFFE7EFF5),
    surface = Color(0xFF172634),
    onSurface = Color(0xFFE7EFF5),
    surfaceVariant = Color(0xFF243748),
    onSurfaceVariant = Color(0xFFB6C8D5),
    outline = Color(0xFF8DA3B3),
    outlineVariant = Color(0xFF34495A),
    error = Color(0xFFFFB3BD),
    onError = Color(0xFF581D28),
    errorContainer = Color(0xFF642A36),
    onErrorContainer = Color(0xFFFFD9DF),
)

private val BaseTypography = Typography()
private val ProofTypography = BaseTypography.copy(
    headlineSmall = BaseTypography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleLarge = BaseTypography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = BaseTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = BaseTypography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = BaseTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
)

private val ProofShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
)

internal object ProofStatusColors {
    val warningBgLight = Color(0xFFFFF0CE)
    val warningFgLight = Color(0xFF69490B)
    val warningBgDark = Color(0xFF4A381A)
    val warningFgDark = Color(0xFFFFD996)

    val nightBgLight = Color(0xFFECE5F5)
    val nightFgLight = Color(0xFF5E487C)
    val nightBgDark = Color(0xFF3E3350)
    val nightFgDark = Color(0xFFDBC9F7)
}

@Composable
fun EntreTurnosProofTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) ProofDarkColors else ProofLightColors,
        typography = ProofTypography,
        shapes = ProofShapes,
        content = content,
    )
}
