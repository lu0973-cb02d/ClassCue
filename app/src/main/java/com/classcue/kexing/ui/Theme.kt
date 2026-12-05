package com.classcue.kexing.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * One fixed palette for every phone. Wallpaper-based dynamic colour is not used: it made the
 * alert and warning colours unpredictable, and some wallpapers produced unreadable pairs.
 *
 * Roles used across the app:
 *  - primary: brand blue, main actions and the "listening" state;
 *  - tertiary: amber, warnings that need attention but are not failures (interrupted lesson,
 *    readiness issues);
 *  - error: red, the alert that the teacher is calling the student, and failures;
 *  - success (ClassCueTheme.extra): green, "ready" and "allowed" states.
 * Every container colour is always paired with its on-container colour for text and icons.
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF2B5BB5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9E2FF),
    onPrimaryContainer = Color(0xFF001A43),
    inversePrimary = Color(0xFFB0C6FF),
    secondary = Color(0xFF575E71),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE2F9),
    onSecondaryContainer = Color(0xFF141B2C),
    tertiary = Color(0xFF7A5900),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDEA3),
    onTertiaryContainer = Color(0xFF261900),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFAF9FD),
    onBackground = Color(0xFF1A1B20),
    surface = Color(0xFFFAF9FD),
    onSurface = Color(0xFF1A1B20),
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = Color(0xFF44474F),
    surfaceTint = Color(0xFF2B5BB5),
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF1F0F5),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
    surfaceBright = Color(0xFFFAF9FD),
    surfaceDim = Color(0xFFDAD9DE),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F3F8),
    surfaceContainer = Color(0xFFEEEDF2),
    surfaceContainerHigh = Color(0xFFE8E7EC),
    surfaceContainerHighest = Color(0xFFE3E2E6)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB0C6FF),
    onPrimary = Color(0xFF002C6E),
    primaryContainer = Color(0xFF07419A),
    onPrimaryContainer = Color(0xFFD9E2FF),
    inversePrimary = Color(0xFF2B5BB5),
    secondary = Color(0xFFC0C6DC),
    onSecondary = Color(0xFF2A3042),
    secondaryContainer = Color(0xFF404659),
    onSecondaryContainer = Color(0xFFDCE2F9),
    tertiary = Color(0xFFF2BF48),
    onTertiary = Color(0xFF402D00),
    tertiaryContainer = Color(0xFF5C4200),
    onTertiaryContainer = Color(0xFFFFDEA3),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF121318),
    onBackground = Color(0xFFE3E2E9),
    surface = Color(0xFF121318),
    onSurface = Color(0xFFE3E2E9),
    surfaceVariant = Color(0xFF44474F),
    onSurfaceVariant = Color(0xFFC4C6D0),
    surfaceTint = Color(0xFFB0C6FF),
    inverseSurface = Color(0xFFE3E2E9),
    inverseOnSurface = Color(0xFF2F3036),
    outline = Color(0xFF8E9099),
    outlineVariant = Color(0xFF44474F),
    surfaceBright = Color(0xFF38393F),
    surfaceDim = Color(0xFF121318),
    surfaceContainerLowest = Color(0xFF0D0E13),
    surfaceContainerLow = Color(0xFF1A1B20),
    surfaceContainer = Color(0xFF1E1F25),
    surfaceContainerHigh = Color(0xFF292A2F),
    surfaceContainerHighest = Color(0xFF34343A)
)

/** Colours Material 3 has no role for. */
@Immutable
data class ExtraColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    /** Background behind a matched search term; readable with onSurface text. */
    val highlight: Color
)

private val LightExtra = ExtraColors(
    success = Color(0xFF1B6C3B),
    onSuccess = Color.White,
    successContainer = Color(0xFFA4F4B5),
    onSuccessContainer = Color(0xFF00210C),
    highlight = Color(0xFFFFE08A)
)

private val DarkExtra = ExtraColors(
    success = Color(0xFF89D89B),
    onSuccess = Color(0xFF00391A),
    successContainer = Color(0xFF005229),
    onSuccessContainer = Color(0xFFA4F4B5),
    highlight = Color(0xFF6B5400)
)

private val LocalExtraColors = staticCompositionLocalOf { LightExtra }

/*
 * Chinese text needs more leading than the Material defaults; body sizes keep a 1.5 line height.
 */
private val AppTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 25.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
        bodySmall = bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
        labelLarge = labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelMedium = labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
        labelSmall = labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp)
    )
}

/** Five corner sizes: badges 8, rows and inner cards 12, cards 16, hero cards 20, sheets 28. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/** Standard spacing steps. */
internal object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    /** Horizontal padding of every screen. */
    val screen = 16.dp
}

@Composable
fun ClassCueTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalExtraColors provides if (dark) DarkExtra else LightExtra) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}

/** Access to [ExtraColors] next to MaterialTheme.colorScheme. */
internal object ClassCueColors {
    val extra: ExtraColors
        @Composable get() = LocalExtraColors.current
}

/** Plain text style for small numeric badges, kept readable with tabular-looking spacing. */
internal val BadgeTextStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
