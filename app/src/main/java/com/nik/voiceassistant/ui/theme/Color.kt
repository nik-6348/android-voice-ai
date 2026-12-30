package com.nik.voiceassistant.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/*
 * Brand palette for phones without Material You (Android 11 and older) or when it is off: a calm
 * indigo primary with a teal accent, as Material 3 tonal palettes for light and dark. Screens never
 * use these values directly; they read MaterialTheme.colorScheme (and NikTheme.extended for the few
 * roles Material doesn't have), so dynamic colour and both themes just work.
 */

internal val BrandLightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF4353FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0E3FF),
    onPrimaryContainer = Color(0xFF0A145E),
    inversePrimary = Color(0xFF9EA8FF),
    secondary = Color(0xFF4E5773),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE2E7F7),
    onSecondaryContainer = Color(0xFF141B2E),
    tertiary = Color(0xFF007A6E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF9EF5EA),
    onTertiaryContainer = Color(0xFF00211D),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF6F8FC),
    onBackground = Color(0xFF111521),
    surface = Color(0xFFF6F8FC),
    onSurface = Color(0xFF111521),
    surfaceVariant = Color(0xFFE1E5F0),
    onSurfaceVariant = Color(0xFF464D63),
    surfaceTint = Color(0xFF4353FF),
    inverseSurface = Color(0xFF232838),
    inverseOnSurface = Color(0xFFEEF1FA),
    outline = Color(0xFF747C94),
    outlineVariant = Color(0xFFCDD3E2),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD9DFEC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFDFEFF),
    surfaceContainer = Color(0xFFEEF2FA),
    surfaceContainerHigh = Color(0xFFE5EAF5),
    surfaceContainerHighest = Color(0xFFDCE2F0)
)

internal val BrandDarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF8C9AFF),
    onPrimary = Color(0xFF0D1766),
    primaryContainer = Color(0xFF232F85),
    onPrimaryContainer = Color(0xFFE0E4FF),
    inversePrimary = Color(0xFF4353FF),
    secondary = Color(0xFFB7C0DA),
    onSecondary = Color(0xFF22293F),
    secondaryContainer = Color(0xFF2C344D),
    onSecondaryContainer = Color(0xFFDCE3F7),
    tertiary = Color(0xFF39E0CA),
    onTertiary = Color(0xFF003831),
    tertiaryContainer = Color(0xFF005147),
    onTertiaryContainer = Color(0xFF9DF7E9),
    error = Color(0xFFFF897D),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF090C14),
    onBackground = Color(0xFFEAEEF8),
    surface = Color(0xFF090C14),
    onSurface = Color(0xFFEAEEF8),
    surfaceVariant = Color(0xFF252C40),
    onSurfaceVariant = Color(0xFFB6BFD6),
    surfaceTint = Color(0xFF8C9AFF),
    inverseSurface = Color(0xFFEAEEF8),
    inverseOnSurface = Color(0xFF171C2B),
    outline = Color(0xFF7B85A1),
    outlineVariant = Color(0xFF273047),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF252D42),
    surfaceDim = Color(0xFF070910),
    surfaceContainerLowest = Color(0xFF070910),
    surfaceContainerLow = Color(0xFF111624),
    surfaceContainer = Color(0xFF161C2E),
    surfaceContainerHigh = Color(0xFF1E263D),
    surfaceContainerHighest = Color(0xFF26304B)
)

/** Roles Material 3 has no slot for: success / warning states and code blocks. */
@Immutable
data class ExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val codeBackground: Color,
    val codeText: Color
)

internal val LightExtended = ExtendedColors(
    success = Color(0xFF1B6D2F),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFA6F5A8),
    onSuccessContainer = Color(0xFF002107),
    warning = Color(0xFF7A5900),
    warningContainer = Color(0xFFFFDF9E),
    onWarningContainer = Color(0xFF261A00),
    codeBackground = Color(0xFFF0EEF6),
    codeText = Color(0xFF1F3A5F)
)

internal val DarkExtended = ExtendedColors(
    success = Color(0xFF8AD88E),
    onSuccess = Color(0xFF003911),
    successContainer = Color(0xFF00531B),
    onSuccessContainer = Color(0xFFA6F5A8),
    warning = Color(0xFFF5BF48),
    warningContainer = Color(0xFF5C4300),
    onWarningContainer = Color(0xFFFFDF9E),
    codeBackground = Color(0xFF0E0E13),
    codeText = Color(0xFFB5E3DA)
)
