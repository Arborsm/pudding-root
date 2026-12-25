package studio.pudding.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object PuddingSpace {
    val tiny = 4.dp
    val small = 8.dp
    val gap = 12.dp
    val inset = 16.dp
    val gutter = 20.dp
    val section = 24.dp
    val readingWidth = 600.dp
}

private val Day = lightColorScheme(
    primary = Color(0xFFA33D0B), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE1BC), onPrimaryContainer = Color(0xFF56250C),
    secondary = Color(0xFF78533C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF5E7D9), onSecondaryContainer = Color(0xFF553B2D),
    tertiary = Color(0xFF286351), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD6F0E2), onTertiaryContainer = Color(0xFF154C3A),
    background = Color(0xFFFFF8EF), onBackground = Color(0xFF31231C),
    surface = Color(0xFFFFF8EF), onSurface = Color(0xFF31231C),
    surfaceDim = Color(0xFFEBDFD2), surfaceBright = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFCF8),
    surfaceContainer = Color(0xFFF9EFE4), surfaceContainerHigh = Color(0xFFF5E7D9),
    surfaceContainerHighest = Color(0xFFF1E2D2),
    surfaceVariant = Color(0xFFF1E2D2), onSurfaceVariant = Color(0xFF705C50),
    outline = Color(0xFF907A6B), outlineVariant = Color(0xFFE6D8C9),
    inverseSurface = Color(0xFF392C25), inverseOnSurface = Color(0xFFFFF0E2),
    inversePrimary = Color(0xFFFFB485), surfaceTint = Color(0xFFA33D0B),
)

private val Night = darkColorScheme(
    primary = Color(0xFFFFB485), onPrimary = Color(0xFF532100),
    primaryContainer = Color(0xFF57311D), onPrimaryContainer = Color(0xFFFFE1BC),
    secondary = Color(0xFFE4BFA8), onSecondary = Color(0xFF422B1D),
    secondaryContainer = Color(0xFF48372E), onSecondaryContainer = Color(0xFFFFE5D6),
    tertiary = Color(0xFF98D7BC), onTertiary = Color(0xFF06372A),
    tertiaryContainer = Color(0xFF1D493A), onTertiaryContainer = Color(0xFFB3F3D6),
    background = Color(0xFF1C1613), onBackground = Color(0xFFFFF0E2),
    surface = Color(0xFF1C1613), onSurface = Color(0xFFFFF0E2),
    surfaceDim = Color(0xFF1C1613), surfaceBright = Color(0xFF4E4037),
    surfaceContainerLowest = Color(0xFF140F0D), surfaceContainerLow = Color(0xFF2A211C),
    surfaceContainer = Color(0xFF322821), surfaceContainerHigh = Color(0xFF392C25),
    surfaceContainerHighest = Color(0xFF48372E),
    surfaceVariant = Color(0xFF48372E), onSurfaceVariant = Color(0xFFD4BFB0),
    outline = Color(0xFFAA9282), outlineVariant = Color(0xFF514036),
    inverseSurface = Color(0xFFFFF0E2), inverseOnSurface = Color(0xFF392C25),
    inversePrimary = Color(0xFFA33D0B), surfaceTint = Color(0xFFFFB485),
)

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = height.sp, fontWeight = weight)

private val Type = Typography(
    headlineLarge = type(32, 40, FontWeight.Bold),
    headlineMedium = type(26, 34, FontWeight.Bold),
    titleLarge = type(22, 30, FontWeight.SemiBold),
    titleMedium = type(18, 26, FontWeight.SemiBold),
    bodyLarge = type(16, 26), bodyMedium = type(14, 22), bodySmall = type(12, 18),
    labelLarge = type(15, 22, FontWeight.SemiBold), labelMedium = type(13, 20, FontWeight.Medium),
)

@Composable
fun PuddingTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) Night else Day,
        shapes = Corners,
        typography = Type,
        content = content,
    )
}
