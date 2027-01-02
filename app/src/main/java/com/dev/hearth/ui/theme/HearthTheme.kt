package com.dev.hearth.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.dev.hearth.data.model.TerminalStyle

// Warm Hearth (Ember & Stone): warm architectural stone neutrals paired with one terracotta ember accent.
private val HearthLightColors = lightColorScheme(
    primary = Color(0xFFA63D16),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF8DCCF),
    onPrimaryContainer = Color(0xFF4F1A06),
    secondary = Color(0xFF57524C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7E1D8),
    onSecondaryContainer = Color(0xFF2B2723),
    tertiary = Color(0xFF16653E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD5EFE0),
    onTertiaryContainer = Color(0xFF0A3820),
    background = Color(0xFFF5F2EC),
    onBackground = Color(0xFF1B1917),
    surface = Color(0xFFFBF9F5),
    onSurface = Color(0xFF1B1917),
    surfaceVariant = Color(0xFFEAE4DC),
    onSurfaceVariant = Color(0xFF57524C),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3EFE8),
    surfaceContainer = Color(0xFFFBF9F5),
    surfaceContainerHigh = Color(0xFFEBE6DE),
    surfaceContainerHighest = Color(0xFFE2DCD2),
    outline = Color(0xFF736C63),
    outlineVariant = Color(0xFFDCD5CA),
    error = Color(0xFFB0231B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFADAD7),
    onErrorContainer = Color(0xFF5B120E),
)

private val HearthDarkColors = darkColorScheme(
    primary = Color(0xFFEE8255),
    onPrimary = Color(0xFF1F0D06),
    primaryContainer = Color(0xFF4A2112),
    onPrimaryContainer = Color(0xFFFFD6C4),
    secondary = Color(0xFFB0A89E),
    onSecondary = Color(0xFF1D1A17),
    secondaryContainer = Color(0xFF302C27),
    onSecondaryContainer = Color(0xFFEAE4DB),
    tertiary = Color(0xFF54C688),
    onTertiary = Color(0xFF092415),
    tertiaryContainer = Color(0xFF153A26),
    onTertiaryContainer = Color(0xFFC5F2D7),
    background = Color(0xFF11100E),
    onBackground = Color(0xFFEFECE6),
    surface = Color(0xFF1A1815),
    onSurface = Color(0xFFEFECE6),
    surfaceVariant = Color(0xFF28241F),
    onSurfaceVariant = Color(0xFFB0A89E),
    surfaceContainerLowest = Color(0xFF0D0C0A),
    surfaceContainerLow = Color(0xFF161412),
    surfaceContainer = Color(0xFF1D1A17),
    surfaceContainerHigh = Color(0xFF28241F),
    surfaceContainerHighest = Color(0xFF332E28),
    outline = Color(0xFF8F877D),
    outlineVariant = Color(0xFF322D28),
    error = Color(0xFFF27B74),
    onError = Color(0xFF2B0907),
    errorContainer = Color(0xFF481917),
    onErrorContainer = Color(0xFFFAD2CF),
)

@Immutable
data class LabSemanticColors(
    val ok: Color,
    val warning: Color,
    val onWarning: Color,
    val okContainer: Color,
    val warningContainer: Color,
)

private val LightSemanticColors = LabSemanticColors(
    ok = Color(0xFF16653E),
    warning = Color(0xFF8A4606),
    onWarning = Color(0xFFFFFFFF),
    okContainer = Color(0xFFDAF0E3),
    warningContainer = Color(0xFFF9E6CE),
)

private val DarkSemanticColors = LabSemanticColors(
    ok = Color(0xFF54C688),
    warning = Color(0xFFEBB04E),
    onWarning = Color(0xFF1F1304),
    okContainer = Color(0xFF163826),
    warningContainer = Color(0xFF3E2B10),
)

val LocalLabSemanticColors = staticCompositionLocalOf { LightSemanticColors }

// Deliberate shape scale: 24dp hero/sheets, 20dp panels, 14dp recessed wells/inputs, 12dp controls, 8dp status tags.
private val HearthShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

// Tuned mobile hierarchy: tighter headline tracking for crisp glanceable telemetry, relaxed body leading.
private val HearthTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.15.sp,
    ),
)

@Composable
fun HearthTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> HearthDarkColors
        else -> HearthLightColors
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }
    val semantics = if (darkTheme) DarkSemanticColors else LightSemanticColors
    CompositionLocalProvider(LocalLabSemanticColors provides semantics) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = HearthTypography,
            shapes = HearthShapes,
            content = content,
        )
    }
}

private val TerminalAnsiDarkPalette = listOf(
    Color(0xFF5A554E), Color(0xFFF28B82), Color(0xFF81C995), Color(0xFFFDD663),
    Color(0xFF8AB4F8), Color(0xFFD7AEFB), Color(0xFF78D9EC), Color(0xFFE7E2DA),
    Color(0xFF8C847A), Color(0xFFFFA39A), Color(0xFF9EE4B0), Color(0xFFFFE58F),
    Color(0xFFA8C7FA), Color(0xFFE5C8FF), Color(0xFF9BE7F5), Color(0xFFFFFFFF),
)

private val TerminalAnsiLightPalette = listOf(
    Color(0xFF28241F), Color(0xFFC42B1C), Color(0xFF16653E), Color(0xFF8A4606),
    Color(0xFF0969DA), Color(0xFF8250DF), Color(0xFF1B7C83), Color(0xFF57524C),
    Color(0xFF57524C), Color(0xFFA40E26), Color(0xFF115E34), Color(0xFF743A04),
    Color(0xFF0550AE), Color(0xFF6639BA), Color(0xFF0A666E), Color(0xFF1B1917),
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
