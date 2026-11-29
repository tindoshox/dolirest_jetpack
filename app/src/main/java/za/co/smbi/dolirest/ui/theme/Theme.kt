package za.co.smbi.dolirest.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFA8C9F0),
    secondary = Color(0xFFBBC7DA),
    tertiary = Color(0xFFE2A85C),
    background = Color(0xFF101A19),
    surface = Color(0xFF172321)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF2868A7),
    secondary = Color(0xFF53677E),
    tertiary = Color(0xFF9A5F17),
    background = Color(0xFFF3F6F4),
    surface = Color.White
)

@Composable
fun DolirestTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = Typography,
        content = content
    )
}