package top.cxykevin.alkaid0.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F6FEB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E6FF),
    onPrimaryContainer = Color(0xFF0A2A52),
    secondary = Color(0xFF4E6A8C),
    secondaryContainer = Color(0xFFDCE7F5),
    tertiary = Color(0xFF8A5A00),
    surface = Color(0xFFF7F8FA),
    onSurface = Color(0xFF15181D),
    surfaceVariant = Color(0xFFE6EAF0),
    onSurfaceVariant = Color(0xFF41474F),
    background = Color(0xFFF7F8FA),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF9AA3AE),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF0A2540),
    primaryContainer = Color(0xFF1B3A5C),
    onPrimaryContainer = Color(0xFFD8E6FF),
    secondary = Color(0xFF9DB6D6),
    secondaryContainer = Color(0xFF2C3B4E),
    tertiary = Color(0xFFFFD166),
    surface = Color(0xFF10131A),
    onSurface = Color(0xFFE3E6EB),
    surfaceVariant = Color(0xFF232936),
    onSurfaceVariant = Color(0xFFBFC6D1),
    background = Color(0xFF10131A),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF5C1A17),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF5A626D),
)

@Composable
fun Alkaid0Theme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
