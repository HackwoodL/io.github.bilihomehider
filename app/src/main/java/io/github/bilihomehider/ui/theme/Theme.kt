package io.github.bilihomehider.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// 低饱和 B 站樱粉 Material 3 配色方案（系统不支持动态取色时的回退与 Preview 基准）
private val BiliDarkColors = darkColorScheme(
    primary = Color(0xFFF299B4),
    onPrimary = Color(0xFF3E0A1D),
    primaryContainer = Color(0xFF561D31),
    onPrimaryContainer = Color(0xFFFFD9E3),
    secondary = Color(0xFFE0BDC7),
    onSecondary = Color(0xFF3E262E),
    secondaryContainer = Color(0xFF4C333B),
    onSecondaryContainer = Color(0xFFFFD9E3),
    tertiary = Color(0xFF9CD4E6),
    onTertiary = Color(0xFF0A3542),
    background = Color(0xFF0E1014),
    onBackground = Color(0xFFE6E8EC),
    surface = Color(0xFF0E1014),
    onSurface = Color(0xFFE6E8EC),
    surfaceContainerLowest = Color(0xFF090B0E),
    surfaceContainerLow = Color(0xFF15181E),
    surfaceContainer = Color(0xFF1A1E25),
    surfaceContainerHigh = Color(0xFF222730),
    surfaceContainerHighest = Color(0xFF2C323D),
    onSurfaceVariant = Color(0xFF9EA6B2),
    outline = Color(0xFF454D5A),
    outlineVariant = Color(0xFF2C333E),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF531E21),
    onErrorContainer = Color(0xFFFFDAD6)
)

private val BiliLightColors = lightColorScheme(
    primary = Color(0xFFC84C71),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDCE6),
    onPrimaryContainer = Color(0xFF3D061A),
    secondary = Color(0xFF72555E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFED9E3),
    onSecondaryContainer = Color(0xFF2A151C),
    tertiary = Color(0xFF2D6577),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFAFAFC),
    onBackground = Color(0xFF1A1C20),
    surface = Color(0xFFFAFAFC),
    onSurface = Color(0xFF1A1C20),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F4F7),
    surfaceContainer = Color(0xFFEDEEF2),
    surfaceContainerHigh = Color(0xFFE7E9EE),
    surfaceContainerHighest = Color(0xFFE0E2E8),
    onSurfaceVariant = Color(0xFF555C68),
    outline = Color(0xFF7D8490),
    outlineVariant = Color(0xFFD2D6DE)
)

@Composable
fun BiliHiderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> BiliDarkColors
        else -> BiliLightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
