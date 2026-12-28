package sui.k.als.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import sui.k.als.*

val KEY_LABEL_COLOR = 0x9977767B.toInt()

private val Night = darkColorScheme(
    primary = Color(0xFFFFB57C), onPrimary = Color(0xFF4B2300),
    primaryContainer = Color(0xFF5D3214), onPrimaryContainer = Color(0xFFFFDCC4),
    secondaryContainer = Color(0xFF5D3214), onSecondaryContainer = Color(0xFFFFDCC4),
    background = Color(0xFF0E1014), surface = Color(0xFF0E1014),
    surfaceContainerLowest = Color(0xFF0B0C10), surfaceContainerLow = Color(0xFF252B33),
    surfaceContainer = Color(0xFF2B3038), surfaceContainerHigh = Color(0xFF323842),
    surfaceContainerHighest = Color(0xFF404752), surfaceVariant = Color(0xFF303743),
    onSurface = Color(0xFFF5F6FC), onBackground = Color(0xFFF5F6FC),
    onSurfaceVariant = Color(0xFFC5CBD5), outline = Color(0xFF676D7F), outlineVariant = Color(0xFF444A55)
)
private val Day = lightColorScheme(
    primary = Color(0xFF075CC1), onPrimary = Color.White,
    primaryContainer = Color(0xFFDEEDFF), onPrimaryContainer = Color(0xFF073F82),
    secondary = Color(0xFF415775), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1EEFF), onSecondaryContainer = Color(0xFF064FAD),
    tertiary = Color(0xFF006E76), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD3F3F3), onTertiaryContainer = Color(0xFF00484D),
    background = Color(0xFFF5F7FA), surface = Color(0xFFF5F7FA),
    surfaceBright = Color.White, surfaceDim = Color(0xFFDFE4EB),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF0F3F7), surfaceContainerHigh = Color(0xFFE9EEF4),
    surfaceContainerHighest = Color(0xFFE1E7EF), surfaceVariant = Color(0xFFEBF0F5),
    onSurface = Color(0xFF17202B), onBackground = Color(0xFF17202B),
    onSurfaceVariant = Color(0xFF505F71), outline = Color(0xFF718094),
    outlineVariant = Color(0xFFD9E0E9), surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF222C38), inverseOnSurface = Color(0xFFF5F7FA),
    inversePrimary = Color(0xFFA7CCFF),
    error = Color(0xFFB4232E), onError = Color.White,
    errorContainer = Color(0xFFFFE5E6), onErrorContainer = Color(0xFF891720)
)

internal val ColorScheme.runningColor: Color
    get() = if (surface.luminance() > .5f) Color(0xFF14723E) else Color(0xFF64E9AC)

internal val ColorScheme.pendingColor: Color
    get() = if (surface.luminance() > .5f) Color(0xFF905000) else Color(0xFFFFC064)

@Composable
fun ALSTheme(content: @Composable () -> Unit) {
    val family = localFont.current
    fun style(fontSize: Int, lineHeight: Int) = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
        fontSize = fontSize.sp,
        lineHeight = lineHeight.sp
    )
    MaterialTheme(
        motionScheme = MotionScheme.expressive(),
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) Night else Day, shapes = Shapes(large = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)), typography = Typography(
            displayLarge = style(57, 63),
            displayMedium = style(48, 54),
            displaySmall = style(45, 51),
            headlineLarge = style(36, 42),
            headlineMedium = style(24, 30),
            headlineSmall = style(22, 28),
            titleLarge = style(21, 28),
            titleMedium = style(16, 23),
            titleSmall = style(15, 21),
            bodyLarge = style(16, 23),
            bodyMedium = style(15, 21),
            bodySmall = style(13, 19),
            labelLarge = style(15, 21),
            labelMedium = style(13, 19),
            labelSmall = style(12, 15)
        ), content = content
    )
}