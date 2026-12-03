package id.sukioffice.chat.ui.theme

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

// Hijau zamrud gelap (dark-first) + aksen amber hangat.

private val EmeraldPrimaryDark = Color(0xFF34D399)
private val EmeraldContainerDark = Color(0xFF0B3D2E)
private val AmberAccent = Color(0xFFF2B544)
private val AmberAccentDark = Color(0xFFB7791F)

private val DarkColors = darkColorScheme(
    primary = EmeraldPrimaryDark,
    onPrimary = Color(0xFF06281C),
    primaryContainer = EmeraldContainerDark,
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF8FD6B4),
    onSecondary = Color(0xFF06281C),
    secondaryContainer = Color(0xFF1E3D2F),
    onSecondaryContainer = Color(0xFFC8EBD8),
    tertiary = AmberAccent,
    onTertiary = Color(0xFF2B1D02),
    tertiaryContainer = Color(0xFF4A3410),
    onTertiaryContainer = Color(0xFFFFE1A1),
    background = Color(0xFF0E1512),
    onBackground = Color(0xFFE7EFEA),
    surface = Color(0xFF16201B),
    onSurface = Color(0xFFE7EFEA),
    surfaceVariant = Color(0xFF1E2B25),
    onSurfaceVariant = Color(0xFFB9C9BE),
    outline = Color(0xFF3A4A41),
    error = Color(0xFFFFB4AB)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B6B3A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFBFE8CD),
    onPrimaryContainer = Color(0xFF083D22),
    secondary = Color(0xFF2E7D32),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6EDD9),
    onSecondaryContainer = Color(0xFF12351B),
    tertiary = AmberAccentDark,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE9BD),
    onTertiaryContainer = Color(0xFF4A3410),
    background = Color(0xFFF6F8F6),
    onBackground = Color(0xFF1A1C1A),
    surface = Color.White,
    onSurface = Color(0xFF1A1C1A),
    surfaceVariant = Color(0xFFE8EDE8),
    onSurfaceVariant = Color(0xFF4A554E),
    outline = Color(0xFFB9C4BB)
)

private val SukiTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

private val SukiShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp)
)

@Composable
fun SukiChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = SukiTypography,
        shapes = SukiShapes,
        content = content
    )
}
