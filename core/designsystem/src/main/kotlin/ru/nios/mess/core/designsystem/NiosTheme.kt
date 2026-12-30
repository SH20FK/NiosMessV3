@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.core.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val NiosLightColorScheme = lightColorScheme(
    primary = Color(0xFF1B54F8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE2FF),
    onPrimaryContainer = Color(0xFF001552),
    inversePrimary = Color(0xFFB3C5FF),
    secondary = Color(0xFF0E6B5E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFBCECE3),
    onSecondaryContainer = Color(0xFF00201B),
    tertiary = Color(0xFF4B5578),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDCE2F9),
    onTertiaryContainer = Color(0xFF0E1730),
    surface = Color(0xFFF4F6FA),
    onSurface = Color(0xFF11141C),
    onSurfaceVariant = Color(0xFF434857),
    inverseSurface = Color(0xFF282D3A),
    inverseOnSurface = Color(0xFFEEF1F8),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF73798A),
    outlineVariant = Color(0xFFC7CDD9),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEDF0F6),
    surfaceContainer = Color(0xFFE6EAF2),
    surfaceContainerHigh = Color(0xFFDFE4EE),
    surfaceContainerHighest = Color(0xFFD6DCE8),
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF11141C),
    scrim = Color(0x660B0E16),
)

val NiosDarkColorScheme = darkColorScheme(
    primary = Color(0xFFB3C5FF),
    onPrimary = Color(0xFF002682),
    primaryContainer = Color(0xFF0039B5),
    onPrimaryContainer = Color(0xFFDCE2FF),
    inversePrimary = Color(0xFF1B54F8),
    secondary = Color(0xFF86D6C7),
    onSecondary = Color(0xFF003830),
    secondaryContainer = Color(0xFF005046),
    onSecondaryContainer = Color(0xFFBCECE3),
    tertiary = Color(0xFFBFC8EC),
    onTertiary = Color(0xFF252E4D),
    tertiaryContainer = Color(0xFF394466),
    onTertiaryContainer = Color(0xFFDCE2F9),
    surface = Color(0xFF0C0F16),
    onSurface = Color(0xFFE4E7F1),
    onSurfaceVariant = Color(0xFFBFC5D6),
    inverseSurface = Color(0xFFE4E7F1),
    inverseOnSurface = Color(0xFF282D3A),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8D93A5),
    outlineVariant = Color(0xFF424858),
    surfaceContainerLowest = Color(0xFF080A0F),
    surfaceContainerLow = Color(0xFF131722),
    surfaceContainer = Color(0xFF181D2A),
    surfaceContainerHigh = Color(0xFF212737),
    surfaceContainerHighest = Color(0xFF2B3245),
    background = Color(0xFF0C0F16),
    onBackground = Color(0xFFE4E7F1),
    scrim = Color(0x99000000),
)

@Immutable
data class NiosExtendedColors(
    val online: Color,
    val secure: Color,
    val secureContainer: Color,
    val onSecureContainer: Color,
)

private val LightExtended = NiosExtendedColors(
    online = Color(0xFF1B8A5A),
    secure = Color(0xFF0E6B5E),
    secureContainer = Color(0xFFCCF2EB),
    onSecureContainer = Color(0xFF00211C),
)

private val DarkExtended = NiosExtendedColors(
    online = Color(0xFF6FE0A9),
    secure = Color(0xFF86D6C7),
    secureContainer = Color(0xFF0E473F),
    onSecureContainer = Color(0xFFBCECE3),
)

val LocalNiosExtendedColors = staticCompositionLocalOf { LightExtended }

fun ColorScheme.toAmoledBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = lerp(surfaceContainerLow, Color.Black, 0.65f),
    surfaceContainer = lerp(surfaceContainer, Color.Black, 0.4f),
    surfaceContainerHigh = lerp(surfaceContainerHigh, Color.Black, 0.25f),
    scrim = Color.Black,
)

val NiosShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    largeIncreased = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)

private val NiosSans = FontFamily.SansSerif

val NiosTypography = Typography(
    displayLarge = TextStyle(fontFamily = NiosSans, fontSize = 57.sp, lineHeight = 64.sp, fontWeight = FontWeight(600), letterSpacing = (-1.0).sp),
    displayMedium = TextStyle(fontFamily = NiosSans, fontSize = 45.sp, lineHeight = 52.sp, fontWeight = FontWeight(600), letterSpacing = (-0.75).sp),
    displaySmall = TextStyle(fontFamily = NiosSans, fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight(700), letterSpacing = (-0.6).sp),
    headlineLarge = TextStyle(fontFamily = NiosSans, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight(700), letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontFamily = NiosSans, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight(600), letterSpacing = (-0.25).sp),
    headlineSmall = TextStyle(fontFamily = NiosSans, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight(600), letterSpacing = 0.sp),
    titleLarge = TextStyle(fontFamily = NiosSans, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight(600), letterSpacing = (-0.15).sp),
    titleMedium = TextStyle(fontFamily = NiosSans, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight(600), letterSpacing = 0.sp),
    titleSmall = TextStyle(fontFamily = NiosSans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight(600), letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontFamily = NiosSans, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight(400), letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontFamily = NiosSans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight(400), letterSpacing = 0.1.sp),
    bodySmall = TextStyle(fontFamily = NiosSans, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight(400), letterSpacing = 0.15.sp, fontFeatureSettings = "tnum"),
    labelLarge = TextStyle(fontFamily = NiosSans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight(600), letterSpacing = 0.sp),
    labelMedium = TextStyle(fontFamily = NiosSans, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight(600), letterSpacing = 0.1.sp, fontFeatureSettings = "tnum"),
    labelSmall = TextStyle(fontFamily = NiosSans, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight(600), letterSpacing = 0.15.sp, fontFeatureSettings = "tnum"),
    displayLargeEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 57.sp, lineHeight = 64.sp, fontWeight = FontWeight(700), letterSpacing = (-1.0).sp),
    displayMediumEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 45.sp, lineHeight = 52.sp, fontWeight = FontWeight(700), letterSpacing = (-0.75).sp),
    displaySmallEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight(800), letterSpacing = (-0.6).sp),
    headlineLargeEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight(800), letterSpacing = (-0.5).sp),
    headlineMediumEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight(700), letterSpacing = (-0.25).sp),
    headlineSmallEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight(700), letterSpacing = 0.sp),
    titleLargeEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight(700), letterSpacing = (-0.15).sp),
    titleMediumEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight(700), letterSpacing = 0.sp),
    titleSmallEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight(700), letterSpacing = 0.sp),
    bodyLargeEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight(500), letterSpacing = 0.sp),
    bodyMediumEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight(500), letterSpacing = 0.1.sp),
    bodySmallEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight(500), letterSpacing = 0.15.sp, fontFeatureSettings = "tnum"),
    labelLargeEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight(700), letterSpacing = 0.sp),
    labelMediumEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight(700), letterSpacing = 0.1.sp, fontFeatureSettings = "tnum"),
    labelSmallEmphasized = TextStyle(fontFamily = NiosSans, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight(700), letterSpacing = 0.15.sp, fontFeatureSettings = "tnum"),
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Composable
fun NiosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val base = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> NiosDarkColorScheme
        else -> NiosLightColorScheme
    }
    val amoled = darkTheme && amoledBlack
    val colorScheme = remember(base, amoled) { if (amoled) base.toAmoledBlack() else base }

    CompositionLocalProvider(
        LocalReducedMotion provides observeReducedMotion(),
        LocalNiosExtendedColors provides if (darkTheme) DarkExtended else LightExtended,
        LocalTonalElevationEnabled provides !amoled,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            shapes = NiosShapes,
            typography = NiosTypography,
            content = content,
        )
    }
}

object NiosThemeDefaults {
    val extendedColors: NiosExtendedColors
        @Composable get() = LocalNiosExtendedColors.current
}
