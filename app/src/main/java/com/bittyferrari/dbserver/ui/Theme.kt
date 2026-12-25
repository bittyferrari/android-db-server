package com.bittyferrari.dbserver.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 品牌色：深青綠 + 琥珀，和 App 圖示一致 */
object Brand {
    val teal = Color(0xFF14897E)
    val ink = Color(0xFF063A43)
    val amber = Color(0xFFFFB938)
    val gradient = Brush.linearGradient(listOf(teal, ink))
}

private val Light = lightColorScheme(
    primary = Color(0xFF0B6B63), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEBE5), onPrimaryContainer = Color(0xFF05302D),
    secondary = Color(0xFF4A635F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E8E4), onSecondaryContainer = Color(0xFF1E3532),
    tertiary = Color(0xFF8A5200), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE3BC), onTertiaryContainer = Color(0xFF2C1700),
    background = Color(0xFFF4F7F6), onBackground = Color(0xFF161D1C),
    surface = Color(0xFFF4F7F6), onSurface = Color(0xFF161D1C),
    surfaceVariant = Color(0xFFDEE6E4), onSurfaceVariant = Color(0xFF4A5653),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEBF1EF), surfaceContainerHigh = Color(0xFFE5ECEA), surfaceContainerHighest = Color(0xFFDFE7E5),
    outline = Color(0xFF74807D), outlineVariant = Color(0xFFD6DFDC),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFBE0DD), onErrorContainer = Color(0xFF5C120D),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF7AD6C9), onPrimary = Color(0xFF003732),
    primaryContainer = Color(0xFF0E4F49), onPrimaryContainer = Color(0xFFC4F0E8),
    secondary = Color(0xFFB1CCC6), onSecondary = Color(0xFF1C3531),
    secondaryContainer = Color(0xFF2C403C), onSecondaryContainer = Color(0xFFD3E7E2),
    tertiary = Brand.amber, onTertiary = Color(0xFF452B00),
    tertiaryContainer = Color(0xFF5F3F00), onTertiaryContainer = Color(0xFFFFDDB0),
    background = Color(0xFF0E1514), onBackground = Color(0xFFDDE4E2),
    surface = Color(0xFF0E1514), onSurface = Color(0xFFDDE4E2),
    surfaceVariant = Color(0xFF3B4644), onSurfaceVariant = Color(0xFFB5C1BE),
    surfaceContainerLowest = Color(0xFF090F0E), surfaceContainerLow = Color(0xFF182120),
    surfaceContainer = Color(0xFF1B2423), surfaceContainerHigh = Color(0xFF242D2C), surfaceContainerHighest = Color(0xFF2F3837),
    outline = Color(0xFF87938F), outlineVariant = Color(0xFF35403E),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF5C1A16), onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp)),
        content = content,
    )
}
