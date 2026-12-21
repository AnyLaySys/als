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
    primary = Color(0xFFA7B8FF), onPrimary = Color(0xFF10214F),
    primaryContainer = Color(0xFF293962), onPrimaryContainer = Color(0xFFDBE3FF),
    secondaryContainer = Color(0xFF293962), onSecondaryContainer = Color(0xFFD9E1FF),
    background = Color(0xFF101115), surface = Color(0xFF101115),
    surfaceContainerLowest = Color(0xFF0B0C10), surfaceContainerLow = Color(0xFF191B22),
    surfaceContainer = Color(0xFF20232C), surfaceContainerHigh = Color(0xFF262933),
    surfaceContainerHighest = Color(0xFF303440), surfaceVariant = Color(0xFF282C36),
    onSurface = Color(0xFFF5F6FC), onBackground = Color(0xFFF5F6FC),
    onSurfaceVariant = Color(0xFFA7ADBD), outline = Color(0xFF676D7F), outlineVariant = Color(0xFF30333E)
)
private val Day = lightColorScheme(
    primary = Color(0xFF3153D7), onPrimary = Color.White,
    primaryContainer = Color(0xFFE1E8FF), onPrimaryContainer = Color(0xFF1D3797),
    secondaryContainer = Color(0xFFE1E8FF), onSecondaryContainer = Color(0xFF1D3797),
    background = Color(0xFFF3F5FA), surface = Color(0xFFF3F5FA),
    surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFEBEFF7),
    surfaceContainerHigh = Color(0xFFE7EBF5), surfaceContainerHighest = Color(0xFFE1E6F2),
    onSurface = Color(0xFF161C2B), onBackground = Color(0xFF161C2B),
    onSurfaceVariant = Color(0xFF57617A), outlineVariant = Color(0xFFDFE3EF)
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
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) Night else Day, shapes = Shapes(large = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)), typography = Typography(
            displayLarge = style(57, 63),
            displayMedium = style(48, 54),
            displaySmall = style(45, 51),
            headlineLarge = style(36, 42),
            headlineMedium = style(30, 36),
            headlineSmall = style(27, 33),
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