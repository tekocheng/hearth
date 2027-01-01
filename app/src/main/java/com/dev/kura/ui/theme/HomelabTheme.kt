package com.dev.kura.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dev.kura.data.model.TerminalStyle

// Graphite + Mineral Teal palette paired with soft tonal surface steps inspired by KernelSU/Miuix.
private val HomelabLightColors = lightColorScheme(
    primary = Color(0xFF0E6B67),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6ECEA),
    onPrimaryContainer = Color(0xFF0A4B48),
    secondary = Color(0xFF495460),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF1F3F6),
    onBackground = Color(0xFF151A1F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF151A1F),
    surfaceVariant = Color(0xFFE4E9EE),
    onSurfaceVariant = Color(0xFF495460),
    surfaceContainerLow = Color(0xFFF8F9FB),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE9EDF2),
    surfaceContainerHighest = Color(0xFFDEE4EB),
    outline = Color(0xFF6B7682),
    outlineVariant = Color(0xFFD6DDE4),
    error = Color(0xFFB42318),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCE4E2),
    onErrorContainer = Color(0xFF4A0F0A),
)

private val HomelabDarkColors = darkColorScheme(
    primary = Color(0xFF2FA6A0),
    onPrimary = Color(0xFF071616),
    primaryContainer = Color(0xFF173535),
    onPrimaryContainer = Color(0xFFA0E4E0),
    secondary = Color(0xFF9AA5B1),
    onSecondary = Color(0xFF12171B),
    background = Color(0xFF0D1013),
    onBackground = Color(0xFFECEFF2),
    surface = Color(0xFF161B21),
    onSurface = Color(0xFFECEFF2),
    surfaceVariant = Color(0xFF202730),
    onSurfaceVariant = Color(0xFF9AA5B1),
    surfaceContainerLow = Color(0xFF12161B),
    surfaceContainer = Color(0xFF161B21),
    surfaceContainerHigh = Color(0xFF1D242C),
    surfaceContainerHighest = Color(0xFF252E38),
    outline = Color(0xFF535E6A),
    outlineVariant = Color(0xFF252D36),
    error = Color(0xFFEB6E6B),
    onError = Color(0xFF290A09),
    errorContainer = Color(0xFF3E1817),
    onErrorContainer = Color(0xFFF8CCC9),
)

@Immutable
data class LabSemanticColors(
    val ok: Color,
    val warning: Color,
    val onOk: Color,
)

private val LightSemanticColors = LabSemanticColors(
    ok = Color(0xFF166534),
    warning = Color(0xFF8F4B00),
    onOk = Color(0xFFFFFFFF),
)

private val DarkSemanticColors = LabSemanticColors(
    ok = Color(0xFF49B97D),
    warning = Color(0xFFE0A64B),
    onOk = Color(0xFF0A1811),
)

val LocalLabSemanticColors = staticCompositionLocalOf { LightSemanticColors }

// Rounded card hierarchy: 16dp panels, 12dp nested containers, 10dp controls, 6dp tags.
private val HomelabShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

@Composable
fun HomelabTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> HomelabDarkColors
        else -> HomelabLightColors
    }
    val semantics = if (darkTheme) DarkSemanticColors else LightSemanticColors
    CompositionLocalProvider(LocalLabSemanticColors provides semantics) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = HomelabShapes,
            content = content,
        )
    }
}

private val TerminalAnsiDarkPalette = listOf(
    Color(0xFF4E555E), Color(0xFFF28B82), Color(0xFF81C995), Color(0xFFFDD663),
    Color(0xFF8AB4F8), Color(0xFFD7AEFB), Color(0xFF78D9EC), Color(0xFFE3E6EB),
    Color(0xFF7B838E), Color(0xFFFFA39A), Color(0xFF9EE4B0), Color(0xFFFFE58F),
    Color(0xFFA8C7FA), Color(0xFFE5C8FF), Color(0xFF9BE7F5), Color(0xFFFFFFFF),
)

private val TerminalAnsiLightPalette = listOf(
    Color(0xFF24292F), Color(0xFFCF222E), Color(0xFF1A7F37), Color(0xFF9A6700),
    Color(0xFF0969DA), Color(0xFF8250DF), Color(0xFF1B7C83), Color(0xFF57606A),
    Color(0xFF57606A), Color(0xFFA40E26), Color(0xFF116329), Color(0xFF7D4E00),
    Color(0xFF0550AE), Color(0xFF6639BA), Color(0xFF0A666E), Color(0xFF151A1F),
)

fun resolveTerminalAnsiColor(code: Int, isDark: Boolean): Color {
    if (code and TerminalStyle.RGB_FLAG != 0) {
        return Color((code and 0xFFFFFF) or 0xFF000000.toInt())
    }
    if (code in 0..15) {
        return if (isDark) TerminalAnsiDarkPalette[code] else TerminalAnsiLightPalette[code]
    }
    if (code in 16..231) {
        val v = code - 16
        val r = xtermCubeChannel(v / 36)
        val g = xtermCubeChannel((v / 6) % 6)
        val b = xtermCubeChannel(v % 6)
        return Color(red = r, green = g, blue = b)
    }
    if (code in 232..255) {
        val level = 8 + (code - 232) * 10
        return Color(red = level, green = level, blue = level)
    }
    return Color.Unspecified
}

private fun xtermCubeChannel(index: Int): Int = if (index == 0) 0 else 55 + index * 40
