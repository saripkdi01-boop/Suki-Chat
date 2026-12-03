package id.sukioffice.chat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1B7A43),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFBFE8CD),
    secondary = Color(0xFF2E7D32),
    tertiary = Color(0xFF00897B),
    background = Color(0xFFF6F8F6),
    surface = Color.White,
    onBackground = Color(0xFF1A1C1A),
    onSurface = Color(0xFF1A1C1A)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7ED491),
    onPrimary = Color(0xFF00330F),
    primaryContainer = Color(0xFF14532A),
    secondary = Color(0xFF81C784),
    background = Color(0xFF121412),
    surface = Color(0xFF1C1F1C),
    onBackground = Color(0xFFE8EDE8),
    onSurface = Color(0xFFE8EDE8)
)

@Composable
fun SukiChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Typography(),
        content = content
    )
}
