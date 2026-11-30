package com.shilapi.xcertplay.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours the two surfaces are drawn with.
 *
 * Two palettes, chosen by [isSystemInDarkTheme]: a head unit is read at night as often as in
 * daylight, and following the unit is what a driver expects rather than a switch of our own.
 *
 * Where this departs from Material's defaults, it is on purpose:
 *
 * - the dark background is `#0A0C0E`, not black — a pure black page turns the 1 dp card borders
 *   into glowing hairlines on an LCD panel;
 * - the dark primary is a deep blue with light text instead of a bright fill, because a large lit
 *   button at night is glare in the driver's face;
 * - the light background is `#F4F6F8`, not white, for the same reason in reverse.
 *
 * Contrast was checked against WCAG AA: body text is 6:1 or better on both, primary text 15:1.
 */
@Immutable
data class HiCarColors(
    val ok: Color,
    val warn: Color,
    val danger: Color,
    val border: Color,
    val surface2: Color,
    val primaryLine: Color,
    val weak: Color,
    val scrim: Color,
)

private val DarkHiCarColors = HiCarColors(
    ok = Color(0xFF5FD39B),
    warn = Color(0xFFF5C06B),
    danger = Color(0xFFFF8A80),
    border = Color(0xFF2A3036),
    surface2 = Color(0xFF1C2126),
    primaryLine = Color(0xFF5A86C4),
    weak = Color(0xFF16273F),
    scrim = Color(0x9E000000),
)

private val LightHiCarColors = HiCarColors(
    ok = Color(0xFF14794A),
    warn = Color(0xFF9A6100),
    danger = Color(0xFFB3261E),
    border = Color(0xFFDCE1E7),
    surface2 = Color(0xFFEEF1F5),
    primaryLine = Color(0xFF1D63D2),
    weak = Color(0xFFE7EEFB),
    scrim = Color(0xB3000000),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF1B3A63),
    onPrimary = Color(0xFFD6E6FF),
    primaryContainer = Color(0xFF16273F),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFF5A86C4),
    onSecondary = Color(0xFF0A0C0E),
    background = Color(0xFF0A0C0E),
    onBackground = Color(0xFFECF0F3),
    surface = Color(0xFF14181B),
    onSurface = Color(0xFFECF0F3),
    surfaceVariant = Color(0xFF1C2126),
    onSurfaceVariant = Color(0xFF9AA3AC),
    outline = Color(0xFF2A3036),
    outlineVariant = Color(0xFF2A3036),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF0A0C0E),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF1D63D2),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE7EEFB),
    onPrimaryContainer = Color(0xFF12315F),
    secondary = Color(0xFF1D63D2),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF4F6F8),
    onBackground = Color(0xFF14171A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14171A),
    surfaceVariant = Color(0xFFEEF1F5),
    onSurfaceVariant = Color(0xFF5B636B),
    outline = Color(0xFFDCE1E7),
    outlineVariant = Color(0xFFDCE1E7),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

/**
 * Type scale.
 *
 * One family (the platform's), no font files: a head unit's GPU is already busy decoding the phone's
 * picture, and a bundled font means a cache, a licence and a bigger APK for no gain. The only
 * special case is [code], which is monospaced and wide-spaced because a driver reads six digits from
 * a metre away.
 */
private val HiCarTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Medium),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.Medium),
    )
}

/** The six digits of a connection code: read across a car, so wide and monospaced. */
internal val HiCarCodeStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 68.sp,
    lineHeight = 76.sp,
    letterSpacing = 4.sp,
    fontWeight = FontWeight.Medium,
)

private val HiCarShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(UiSize.radiusSmall),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(UiSize.radius),
    large = androidx.compose.foundation.shape.RoundedCornerShape(UiSize.radius),
)

/** The extra colours Material has no slot for; defaults to the dark set so a preview still draws. */
internal val LocalHiCarColors = staticCompositionLocalOf { DarkHiCarColors }

/** Colours that are not part of the Material scheme. */
internal val hiCarColors: HiCarColors
    @Composable get() = LocalHiCarColors.current

/** Wraps a surface in the palette that matches the unit's own light or dark setting. */
@Composable
internal fun HiCarTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = HiCarTypography,
        shapes = HiCarShapes,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalHiCarColors provides if (darkTheme) DarkHiCarColors else LightHiCarColors,
            content = content,
        )
    }
}
