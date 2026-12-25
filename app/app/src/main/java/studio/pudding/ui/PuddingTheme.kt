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

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

object PuddingSpace {
    val tiny = 4.dp
    val small = 8.dp
    val gap = 12.dp
    val inset = 16.dp
    val gutter = 20.dp
    val section = 20.dp
    val readingWidth = 600.dp
}

/** B2 陶瓷微光现代简约浅色系：中性极淡灰底 + 纯白表面 + 科技蓝主色 + 翡翠绿成功色。 */
private val Day = lightColorScheme(
    primary = Color(0xFF2563EB), onPrimary = Color.White,
    primaryContainer = Color(0xFFEFF4FF), onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF475569), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEF1F6), onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF10B981), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFECFDF5), onTertiaryContainer = Color(0xFF065F46),
    error = Color(0xFFEF4444), onError = Color.White,
    errorContainer = Color(0xFFFEF2F2), onErrorContainer = Color(0xFF991B1B),
    background = Color(0xFFF6F7FA), onBackground = Color(0xFF11141A),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF11141A),
    surfaceDim = Color(0xFFE9ECF2), surfaceBright = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF3F5F9), surfaceContainerHigh = Color(0xFFEEF1F6),
    surfaceContainerHighest = Color(0xFFE5E9F0),
    surfaceVariant = Color(0xFFEEF1F6), onSurfaceVariant = Color(0xFF667085),
    outline = Color(0xFF98A2B3), outlineVariant = Color(0xFFE4E7EC),
    inverseSurface = Color(0xFF141923), inverseOnSurface = Color(0xFFF3F5F8),
    inversePrimary = Color(0xFF60A5FA), surfaceTint = Color(0xFF2563EB),
)

/** B2 陶瓷微光现代简约深色系：深海石板底 + 磨砂深灰表面 + 天蓝主色 + 亮翡翠绿。 */
private val Night = darkColorScheme(
    primary = Color(0xFF60A5FA), onPrimary = Color(0xFF0B1933),
    primaryContainer = Color(0xFF172542), onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF94A3B8), onSecondary = Color(0xFF111827),
    secondaryContainer = Color(0xFF1E2636), onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFF34D399), onTertiary = Color(0xFF032C22),
    tertiaryContainer = Color(0xFF0F2D24), onTertiaryContainer = Color(0xFFA7F3D0),
    error = Color(0xFFF87171), onError = Color(0xFF3B0A0A),
    errorContainer = Color(0xFF2D1418), onErrorContainer = Color(0xFFFECACA),
    background = Color(0xFF0B0E14), onBackground = Color(0xFFF3F5F8),
    surface = Color(0xFF141923), onSurface = Color(0xFFF3F5F8),
    surfaceDim = Color(0xFF0B0E14), surfaceBright = Color(0xFF242C3D),
    surfaceContainerLowest = Color(0xFF080A0F), surfaceContainerLow = Color(0xFF141923),
    surfaceContainer = Color(0xFF181E2B), surfaceContainerHigh = Color(0xFF1C2331),
    surfaceContainerHighest = Color(0xFF252E40),
    surfaceVariant = Color(0xFF1C2331), onSurfaceVariant = Color(0xFF8B95A7),
    outline = Color(0xFF475569), outlineVariant = Color(0xFF232B3A),
    inverseSurface = Color(0xFFF3F5F8), inverseOnSurface = Color(0xFF141923),
    inversePrimary = Color(0xFF2563EB), surfaceTint = Color(0xFF60A5FA),
)

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = height.sp, fontWeight = weight)

private val Type = Typography(
    headlineLarge = type(26, 34, FontWeight.Bold),
    headlineMedium = type(22, 30, FontWeight.Bold),
    titleLarge = type(20, 28, FontWeight.SemiBold),
    titleMedium = type(16, 24, FontWeight.SemiBold),
    bodyLarge = type(15, 22),
    bodyMedium = type(13, 20),
    bodySmall = type(12, 17),
    labelLarge = type(14, 20, FontWeight.SemiBold),
    labelMedium = type(12, 16, FontWeight.Medium),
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
