package sui.k.als.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import sui.k.als.*

val KEY_LABEL_COLOR = 0x9977767B.toInt()

private val Colors = darkColorScheme(
    primary = Color(0xFF71E3C1),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF105344),
    onPrimaryContainer = Color(0xFFD6E2FF),
    secondary = Color(0xFFBEC6DC),
    onSecondary = Color(0xFF283141),
    secondaryContainer = Color(0xFF23433F),
    onSecondaryContainer = Color(0xFFDAE2F9),
    tertiary = Color(0xFFDDBCE0),
    onTertiary = Color(0xFF3F2844),
    tertiaryContainer = Color(0xFF573E5C),
    onTertiaryContainer = Color(0xFFFAD8FD),
    background = Color(0xFF090F11),
    surface = Color(0xFF090F11),
    surfaceVariant = Color(0xFF424751),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF10191B),
    surfaceContainer = Color(0xFF161E20),
    surfaceContainerHigh = Color(0xFF21252C),
    surfaceContainerHighest = Color(0xFF2A2E35),
    onSurface = Color(0xFFE2E2E9),
    onSurfaceVariant = Color(0xFFC3C6D0),
    outline = Color(0xFF8D9099),
    outlineVariant = Color(0xFF424751),
    error = Color(0xFFFFB4AB)
)

@Composable
fun ALSTheme(content: @Composable () -> Unit) {
    val family = localFont.current
    fun style(fontSize: Int, lineHeight: Int) = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = fontSize.sp,
        lineHeight = lineHeight.sp
    )
    MaterialTheme(
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) Colors else lightColorScheme(primary=Color(0xFF006B58),secondaryContainer=Color(0xFFD0F3E9),onSecondaryContainer=Color(0xFF005443),surface=Color(0xFFFCFDFC),background=Color(0xFFFCFDFC),surfaceContainerLow=Color(0xFFF1F6F4),outlineVariant=Color(0xFFDCE5E2)), typography = Typography(
            displayLarge = style(57, 63),
            displayMedium = style(48, 54),
            displaySmall = style(45, 51),
            headlineLarge = style(36, 42),
            headlineMedium = style(30, 36),
            headlineSmall = style(27, 33),
            titleLarge = style(24, 30),
            titleMedium = style(18, 24),
            titleSmall = style(15, 21),
            bodyLarge = style(18, 24),
            bodyMedium = style(15, 21),
            bodySmall = style(12, 18),
            labelLarge = style(15, 21),
            labelMedium = style(12, 18),
            labelSmall = style(12, 15)
        ), content = content
    )
}